"""Offline CPU tests. Only the native tests need a prebuilt verify_lut.exe."""

from pathlib import Path
import subprocess
import tempfile
import unittest
from unittest.mock import Mock

import numpy as np
from numpy.testing import assert_allclose, assert_array_equal
from PIL import Image, ImageCms, PngImagePlugin
import torch

import match
import spectral

CHECKER = Path(__file__).resolve().parents[2] / 'build/color-match/verify_lut.exe'


class FileTest(unittest.TestCase):
    def setUp(self):
        self.root = Path(self.enterContext(tempfile.TemporaryDirectory()))


class StyleTest(FileTest):
    a, b = np.eye(2, 64, dtype=np.float32)
    zones = np.eye(3, dtype=np.float32)

    def test_merge_and_style_roundtrip(self):
        records = {'b': (self.b, self.zones), 'a': (self.a, self.zones), 'c': (-self.a, self.zones)}
        style = match.merge(records)
        self.assertEqual((style.count, style.min_cosine), (3, -1))
        assert_array_equal(style.token, self.b)
        self.assertEqual(match.merge(dict(reversed(records.items()))).serialize(), style.serialize())
        path = self.root / 'style.json'
        for profile in (style, match.merge({'a': records['a']})):
            match.save_json(path, profile.serialize())
            self.assertEqual(match.Style.load(path).serialize(), profile.serialize())

    def test_one_vote_per_distinct_proxy(self):
        gray, copy, red = (self.root / name for name in ('gray.png', 'copy.png', 'red.png'))
        Image.new('L', (16, 16), 128).save(gray)
        Image.new('RGB', (16, 16), (128, 128, 128)).save(copy)
        Image.new('RGB', (16, 16), (180, 0, 0)).save(red)
        model = Mock()
        model.Embedding_Net.side_effect = [torch.from_numpy(v[None]) for v in (self.a, self.b)]
        style = match.make_style(model, [gray, copy, red], 'cpu', 32)
        self.assertEqual(model.Embedding_Net.call_count, 2)
        self.assertEqual((style.count, style.min_cosine), (2, 0))
        assert_allclose(style.token, (self.a + self.b) / np.sqrt(2))
        assert_allclose(style.colors, [[1, .5, .5]] * 3)

    def test_invalid_merge(self):
        for vectors in ([], [self.a] * 13, [2 * self.a], [self.a, -self.a]):
            with self.subTest(count=len(vectors)), self.assertRaises(ValueError):
                match.merge({str(i): (v, self.zones) for i, v in enumerate(vectors)})

    def test_invalid_style(self):
        path = self.root / 'style.json'
        valid = match.merge({'a': (self.a, self.zones)}).serialize()
        for change in (dict(format='other'), dict(weights_sha256='other'), dict(vector=[1]),
                       dict(vector=[0] * 64), dict(zones_linear_srgb=[[1, 0, 0]]),
                       dict(zones_linear_srgb=[[1, 0, -1]] * 3), dict(zones_linear_srgb=[[0] * 3] * 3),
                       dict(references=True), dict(references=13, min_cosine=0), dict(references=2),
                       dict(min_cosine=0), dict(references=2, min_cosine=1.1)):
            with self.subTest(change=change):
                match.save_json(path, valid | change)
                with self.assertRaises(ValueError):
                    match.Style.load(path)


class ImageTest(FileTest):
    def test_grayscale_and_exif_rotation(self):
        path = self.root / 'gray.png'
        gray = np.arange(16 * 24, dtype=np.uint8).reshape(16, 24)
        exif = Image.Exif()
        exif[274] = 6  # 90 degrees clockwise
        Image.fromarray(gray).save(path, exif=exif)
        rgb = match.read_rgb(path, None)
        self.assertEqual(rgb.dtype, np.uint8)
        assert_array_equal(rgb, np.rot90(gray, -1)[..., None].repeat(3, axis=2))

    def test_profiled_jpeg_thumbnail(self):
        path = self.root / 'photo.jpg'
        srgb = ImageCms.ImageCmsProfile(ImageCms.createProfile('sRGB')).tobytes()
        Image.new('RGB', (64, 32), (32, 120, 205)).save(path, icc_profile=srgb, quality=100)
        rgb = match.read_rgb(path, 32)
        self.assertEqual(rgb.shape, (16, 32, 3))
        assert_allclose(rgb[0, 0], [32, 120, 205], atol=2)

    def test_rejects_hdr_and_broken_profile(self):
        path = self.root / 'photo.jpg'
        image = Image.new('RGB', (16, 16))
        image.save(path, xmp=b'<hdrgm:Version>1.0</hdrgm:Version>')
        with self.assertRaises(ValueError):
            match.read_rgb(path, None)
        image.save(path, icc_profile=b'not an ICC profile')
        with self.assertRaises((OSError, ImageCms.PyCMSError, ValueError)):
            match.read_rgb(path, None)

    def test_bad_pngs(self):
        path = self.root / 'bad.png'
        rgb = Image.new('RGB', (16, 16))
        gamma = PngImagePlugin.PngInfo()
        gamma.add(b'gAMA', (100000).to_bytes(4, 'big'))  # linear, not sRGB
        for name, image, options in (
            ('small', Image.new('RGB', (15, 16)), {}), ('narrow proxy', Image.new('RGB', (64, 16)), {}),
            ('alpha', Image.new('RGBA', rgb.size), {}), ('tRNS', rgb, dict(transparency=(0, 0, 0))),
            ('16-bit', Image.new('I;16', rgb.size), {}), ('gamma', rgb, dict(pnginfo=gamma)),
            ('animated', rgb, dict(save_all=True, append_images=[Image.new('RGB', rgb.size, 'red')])),
        ):
            with self.subTest(case=name):
                image.save(path, **options)
                with self.assertRaises(ValueError):
                    match.read_rgb(path, 32)

    def test_rejects_pq_png(self):
        path = self.root / 'hdr.png'
        info = PngImagePlugin.PngInfo()
        info.add(b'cICP', bytes([9, 16, 0, 1]))  # BT.2020 / PQ, full-range RGB
        Image.new('RGB', (16, 16)).save(path, pnginfo=info)
        self.assertIn(b'cICP', path.read_bytes())
        with self.assertRaises(ValueError):
            match.read_rgb(path, None)
        info = PngImagePlugin.PngInfo()
        info.add(b'cICP', bytes([1, 13, 0, 1]))  # sRGB
        Image.new('RGB', (16, 16)).save(path, pnginfo=info)
        self.assertEqual(match.read_rgb(path, None).shape, (16, 16, 3))


class ColorTest(unittest.TestCase):
    ramp = np.linspace(0, 1, 256, dtype=np.float32).reshape(16, 16, 1).repeat(3, axis=2)
    # Three disjoint spectral bands make the fit independent of the engine asset.
    basis = np.repeat(np.eye(3, dtype=np.float32), 27, axis=0)

    def assert_luminance_preserved(self, source, out):
        self.assertTrue(((0 <= out) & (out <= 1)).all())
        y = [.2126, .7152, .0722]
        assert_allclose(spectral.decode(out) @ y, spectral.decode(source) @ y, atol=5e-7)

    def test_keep_linear_luminance(self):
        gray = self.ramp[..., 0]
        source = np.stack([gray, gray ** 2, np.sqrt(gray)], axis=-1)
        grade = np.full_like(source, [1, 0, .3])
        for strength in (.4, 1):
            out = match.finish(source, grade, keep_light=True, strength=strength)
            self.assert_luminance_preserved(source, out)
            self.assertGreater(out[8, 0, 0], source[8, 0, 0])

    def test_zero_strength_is_exact(self):
        for keep_light in (False, True):
            out = match.finish(self.ramp, 1 - self.ramp, keep_light, 0)
            assert_array_equal(out, self.ramp)
            self.assertFalse(np.shares_memory(out, self.ramp))

    def test_spectral_fit_improves_split_tone_without_changing_light(self):
        target = np.repeat([[1, .85, .7], [1, .93, .85], [.7, .85, 1]], 27, axis=1)
        correction, warning = spectral.refine(self.ramp, target, self.basis)
        self.assertIsNotNone(correction, warning)
        self.assertLessEqual(np.abs(correction.gains).max(), .14)
        out = correction.apply(self.ramp)
        self.assert_luminance_preserved(self.ramp, out)
        assert_allclose(correction.apply(self.ramp.reshape(-1, 3)), out.reshape(-1, 3), atol=1e-6)
        fitted = spectral.spectra(spectral.zones(spectral.probes(out)), self.basis)
        neutral = np.ones_like(target)
        self.assertLess(np.linalg.norm(fitted - target), np.linalg.norm(neutral - target))

    def test_no_fit_for_flat_or_already_matched_input(self):
        flat = np.full_like(self.ramp, [.6, .4, .2])
        for code in (flat, self.ramp):
            correction, warning = spectral.refine(code, np.ones((3, 81)), self.basis)
            self.assertIsNone(correction)
            self.assertTrue(warning)


@unittest.skipUnless(CHECKER.is_file(), 'verify_lut.exe not built')
class NativeLutTest(FileTest):
    def test_red_fast_affine_roundtrip(self):
        # Asymmetric channel mixing exposes axis swaps; affine interpolation is exact off-grid.
        def affine(rgb):
            return rgb @ [[.53, .12, .07], [.11, .62, .14], [.17, .04, .69]] + [.03, .12, .08]

        # Cross the checker's 4096-pixel read boundary in both binary formats.
        pixels = np.random.default_rng(42).integers(256, size=(4097, 3), dtype=np.uint8)
        pixels[:5] = [[0, 0, 0], [255, 0, 0], [0, 255, 0], [0, 0, 255], [255, 255, 255]]
        code = pixels.astype(np.float32) / 255
        expected = affine(code)
        for size in (33, 65):
            with self.subTest(size=size):
                path = self.root / f'{size}.cube'
                grid = match.array(match.identity(size, 'cpu')).reshape(-1, 3)
                assert_array_equal(grid[[1, size, size**2]] * (size - 1), np.eye(3))
                match.write_cube(path, affine(grid), size)
                actual, metrics = match.engine_proof(CHECKER, path, code, expected)
                self.assertEqual(metrics['pixels'], len(pixels))
                assert_allclose(actual, expected, atol=3e-5, rtol=0)
                raw = spectral.native(CHECKER, '--rgb8', path, pixels.tobytes())
                assert_allclose(np.frombuffer(raw, np.uint8).reshape(pixels.shape), np.rint(expected * 255), atol=1)

    def test_rejects_invalid_payloads(self):
        path = self.root / 'valid.cube'
        match.write_cube(path, match.array(match.identity(2, 'cpu')).reshape(-1, 3), 2)
        payloads = [('--rgb8', b''), ('--rgb8', b'xy'), ('--cube', b''), ('--cube', bytes(11))]
        for value in (np.nan, np.inf, -.1, 1.1):
            payloads.append(('--cube', np.array([0, value, 1], '<f4').tobytes()))
        for mode, payload in payloads:
            with self.subTest(mode=mode, payload=payload):
                self.assert_rejected(mode, path, payload)

    def test_rejects_bad_cube_rows(self):
        path = self.root / 'bad.cube'
        for last in ('', '0 nan 1', '0 1 0 extra', '0 0 0\n0 0 0'):
            with self.subTest(last=last):
                path.write_text('LUT_3D_SIZE 2\n' + '0 0 0\n' * 7 + last, encoding='ascii')
                self.assert_rejected('--rgb8', path, bytes(3))

    def assert_rejected(self, mode, path, payload):
        result = subprocess.run([CHECKER, mode, path], input=payload, capture_output=True)
        self.assertEqual(result.returncode, 1, result.stderr)
        self.assertTrue(result.stderr)
        self.assertEqual(result.stdout, b'')


if __name__ == '__main__':
    unittest.main()
