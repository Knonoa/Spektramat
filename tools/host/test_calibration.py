"""Run with python -B tools/host/test_calibration.py -v. No network or device."""
from __future__ import annotations

import contextlib
import copy
import importlib.util
import io
import json
import tempfile
import unittest
from pathlib import Path

import numpy as np
import tifffile
from skimage.color import rgb2lab

import calibration as c
import calibration_examples as examples


class CalibrationTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        base = (examples.ROOT/'build/next/calibration').resolve()
        if not base.is_relative_to(examples.ROOT):
            raise ValueError('test directory outside workspace')
        base.mkdir(parents=True, exist_ok=True)
        temp = tempfile.TemporaryDirectory(dir=base)
        cls.root = Path(temp.name).resolve()
        if cls.root.parent != base:
            raise ValueError('unexpected temporary directory')
        cls.addClassCleanup(temp.cleanup)
        cls.inputs = cls.root/'mock'
        examples.synthetic(cls.inputs)

    def setUp(self):
        self.path = self.inputs/'test.json'
        self.data = c.parse((self.inputs/'paired.json').read_bytes())
        self.case = self.data['cases'][0]
        self.data['cases'] = [self.case]

    def evaluate(self, data=None):
        self.path.write_text(json.dumps(self.data if data is None else data), encoding='utf-8')
        return c.evaluate(self.path)

    def change_image(self, side, pixels, **kwargs):
        f = self.inputs/f'edit-{side}.tif'
        tifffile.imwrite(f, pixels, photometric='rgb', metadata=None, **kwargs)
        self.case[side].update(file=f.name, sha256=c.sha(f))

    def test_rgb_transfer_and_lab(self):
        encoded = np.array([[0, .04045, .5], [1, 0, 0], [.9, .2, .1]])
        linear = c.linear(encoded, 'srgb')
        np.testing.assert_allclose(linear[0], [0, .04045/12.92, .21404114048223], atol=1e-12)
        np.testing.assert_allclose(c.to_lab(linear), rgb2lab(encoded, illuminant='D65', observer='2'), atol=1e-10)
        np.testing.assert_allclose(c.to_lab(linear)[1], [53.24, 80.09, 67.20], atol=.02)
        np.testing.assert_allclose(c.linear(np.array([655, 4097, 65535], 'uint16'), 'linear-srgb'),
                                   [655/65535, 4097/65535, 1])
        self.assertAlmostEqual(c.deltaE_ciede2000(np.array([50., 2.6772, -79.7751]),
                                                  np.array([50., 0., -82.7485])), 2.0425, places=4)

    def test_identity_and_bias(self):
        ref = np.full((16, 16, 3), .18)
        sample = ref.copy()
        sample[0, 0] = 0
        def measure():
            return c.measure('g', 'gray', [0, 0, 16, 16], [sample, ref], ['linear-srgb']*2, None)
        self.assertEqual(measure()['de00'], 0)
        sample *= 1.2
        row = measure()
        self.assertAlmostEqual(row['gray_ev_gap'], np.log2(1.2))
        self.assertGreater(row['de00'], 0)
        self.assertGreater(row['delta_L'], 0)

    def test_paired_and_table_summaries(self):
        report, rows = c.evaluate(self.inputs/'paired.json')
        _, table = c.evaluate(self.inputs/'chart.json')
        self.assertEqual(len(rows), 48)
        self.assertEqual(len(report['audit'][0]['alignment']), 4)
        self.assertTrue(all(r['evidence'] == 'synthetic' for r in rows+table+report['summary']))
        np.testing.assert_allclose([r['de00'] for r in rows], [r['de00'] for r in table], atol=.005)
        summary = {(s['scope'], s['key'], s['group']): s for s in report['summary']}
        self.assertEqual(summary['overall', 'all', 'gray']['trusted'], 12)
        self.assertEqual(summary['illuminant', 'mock-B', 'skin']['trusted'], 2)
        self.assertEqual(summary['case', 'chart-mock-A', 'other']['trusted'], 16)
        self.assertAlmostEqual(summary['overall', 'all', 'all']['de00_p95'], 2.027425, places=5)
        self.assertAlmostEqual(summary['overall', 'all', 'all']['de00_median'], 1.055072, places=5)
        self.assertAlmostEqual(summary['overall', 'all', 'gray']['delta_a_mean'], .165881, places=5)

    def test_manual_regions_and_empty_group(self):
        self.case.pop('chart')
        self.case['regions'] = [dict(id='p22', group='gray', box=[176, 176, 15, 18]),
                                dict(id='wall', group='other', box=[80, 80, 24, 24]),
                                dict(id='paint', group='other', box=[32, 80, 18, 20])]
        report, rows = self.evaluate()
        self.assertEqual(len(rows), 3)
        empty = next(r for r in report['summary'] if r['group'] == 'skin')
        self.assertEqual(empty['trusted'], 0)
        self.assertNotIn('de00_mean', empty)
        self.case['regions'][0]['box'] = [80, 81, 18, 18]
        with self.assertRaisesRegex(ValueError, 'overlapping'):
            self.evaluate()

    def test_crop_contract(self):
        for box in ([0, 0, 12, 100], [-5, 0, 240, 160], [0, 0, 480, 160], [True, 0, 240, 160],
                    [0, 0, 240.5, 160], [0, 0, 0, 0]):
            with self.subTest(box=box), self.assertRaises(ValueError):
                c.regions(dict(chart=box), (232, 328, 3))

    def test_both_sides_clipping_and_texture(self):
        a = np.full((20, 20, 3), .1)
        b = a.copy()
        def measure():
            return c.measure('a', 'other', [0, 0, 20, 20], [a, b], ['linear-srgb']*2, None)
        a[0, :10, 0] = 0
        b[1, :10, 2] = 1
        self.assertEqual(measure()['joint_pixels'], 380)
        self.assertEqual(measure()['status'], 'ok')
        b[1, 10, 2] = 1
        clipped = measure()
        self.assertEqual((clipped['status'], clipped['sample_low'], clipped['reference_high']), ('clipped', 10, 11))
        self.assertNotIn('de00', clipped)
        b[:] = .1
        b[:10] = .16
        uneven = measure()
        self.assertEqual(uneven['status'], 'nonuniform')
        self.assertNotIn('de00', uneven)
        self.assertLess(uneven['reference_radius95'], c.LIMITS['max_lab_radius95'])
        a[::2] = .9
        self.assertGreater(measure()['sample_radius95'], c.LIMITS['max_lab_radius95'])

    def test_coverage_and_gray_order(self):
        _, rows = self.evaluate()
        rows[18], rows[20] = rows[20], rows[18]
        with self.assertRaisesRegex(ValueError, 'descending'):
            c.quality(rows, True, self.case['exposure'])
        for r in rows[:7]:
            r['status'] = 'clipped'
        with self.assertRaisesRegex(ValueError, 'coverage'):
            c.quality(rows, True, self.case['exposure'])

    def test_exposure_is_not_fitted(self):
        for change in (dict(basis='unknown'), dict(anchor='p01'), dict(anchor='p19'), dict(sample_ev=True),
                       dict(reference_ev=.11), dict(sample_ev=float('nan')), dict(sample_ev=1e100)):
            bad = copy.deepcopy(self.data)
            bad['cases'][0]['exposure'].update(change)
            with self.subTest(change=change), self.assertRaises(ValueError):
                self.evaluate(bad)
        ref = tifffile.imread(self.inputs/self.case['reference']['file'])
        ref[176:200, 176:200] = round(.30*65535)
        self.change_image('reference', ref)
        with self.assertRaisesRegex(ValueError, 'gray exposure mismatch'):
            self.evaluate()
        ref[176:200, 176:200, 1] = 0
        self.change_image('reference', ref)
        with self.assertRaisesRegex(ValueError, 'trusted gray'):
            self.evaluate()

    def test_ev_gap_recovered_without_gray_normalization(self):
        data = c.parse((self.inputs/'chart.json').read_bytes())
        report, rows = self.evaluate(data)
        measured = next(row for row in rows if row['patch'] == 'p22')
        gap = np.log2(measured['sample_Y']/.18)
        self.assertNotAlmostEqual(gap, 0, places=4)
        self.assertAlmostEqual(report['audit'][0]['anchor_ev_gap'], gap, places=9)
        self.assertGreater(abs(measured['delta_L']), .01)

    def test_rejected_patch_stays_in_denominator(self):
        ref = tifffile.imread(self.inputs/self.case['reference']['file'])
        ref[32:56, 32:56, 2] = 65535
        self.change_image('reference', ref)
        report, rows = self.evaluate()
        self.assertNotIn('de00', rows[0])
        skin = next(s for s in report['summary'] if s['group'] == 'skin')
        self.assertEqual((skin['patches'], skin['trusted'], skin['clipped']), (2, 1, 1))
        self.assertEqual(skin['de00_mean'], rows[1]['de00'])
        self.assertEqual(skin['reference_high_fraction'], .5)

    def test_bad_alignment(self):
        for points in (None, [], [[26, 26]]*3, [[44, 44], [92, 44], [44, 188]],
                       [[26, 26], [74, 26], [122, 26]], [[0, 0], [26, 26], [302, 206]]):
            bad = copy.deepcopy(self.data)
            bad['cases'][0]['checkpoints'] = points
            with self.subTest(points=points), self.assertRaises(ValueError):
                self.evaluate(bad)
        ref = tifffile.imread(self.inputs/self.case['reference']['file'])
        self.change_image('reference', np.roll(ref, 3, axis=1))
        with self.assertRaisesRegex(ValueError, 'alignment'):
            self.evaluate()
        self.change_image('reference', ref[:-1])
        with self.assertRaisesRegex(ValueError, 'size mismatch'):
            self.evaluate()

    def test_image_contract(self):
        im = np.full((232, 328, 3), .2, dtype=np.float32)
        for value in (np.nan, np.inf, -.1, 1.01):
            im[0, 0, 0] = value  # outside all ROIs
            self.change_image('sample', im)
            with self.subTest(value=value), self.assertRaisesRegex(ValueError, 'SDR image'):
                self.evaluate()
        im[0, 0, 0] = .2
        for bad in (np.zeros((232, 328, 4), dtype=np.uint8), im.astype(np.float64),
                    im.astype(np.int16), np.stack([im, im])):
            self.change_image('sample', bad)
            with self.subTest(shape=bad.shape), self.assertRaises(ValueError):
                self.evaluate()
        self.change_image('sample', im, extratags=[(274, 'H', 1, 6, False)])
        with self.assertRaisesRegex(ValueError, 'orientation'):
            self.evaluate()

    def test_corrupt_tiff(self):
        sample = self.case['sample']
        raw = (self.inputs/sample['file']).read_bytes()
        path = self.inputs/'broken.tif'
        for bad in (raw[:6], raw[:-12], b'not TIFF'):
            path.write_bytes(bad)
            sample.update(file=path.name, sha256=c.sha(path))
            with self.assertRaisesRegex(ValueError, 'broken.tif'):
                self.evaluate()

    def test_icc_and_transfer(self):
        profiles = examples.ROOT/'engine/src/main/assets/icc'
        im = tifffile.imread(self.inputs/self.case['sample']['file'])
        self.change_image('sample', im, iccprofile=(profiles/'srgb-encoded.icc').read_bytes())
        report, _ = self.evaluate()
        self.assertEqual(report['audit'][0]['sample']['icc_sha256'], c.PROFILES['srgb'])
        for name in ('srgb-linear.icc', 'p3-encoded.icc'):
            self.change_image('sample', im, iccprofile=(profiles/name).read_bytes())
            with self.assertRaisesRegex(ValueError, 'ICC'):
                self.evaluate()
        self.change_image('sample', im, description='Spektramat; sRGB; CCTF=false; IEEE float32')
        with self.assertRaisesRegex(ValueError, 'CCTF'):
            self.evaluate()
        self.case['sample']['space'] = 'adobe-rgb'
        with self.assertRaisesRegex(ValueError, 'convert'):
            self.evaluate()

    def test_table_validation(self):
        self.data = c.parse((self.inputs/'chart.json').read_bytes())
        asset = self.data['cases'][0]['reference']
        original = c.parse((self.inputs/asset['file']).read_bytes())
        for edit in [lambda t: t.update(illuminant='D50'), lambda t: t.update(role='measured_chart'),
                     lambda t: t.update(chart_id='different-card'),
                     lambda t: t['lab_d65_2'].pop('p01'), lambda t: t['lab_d65_2'].update(p01=[30, 0]),
                     lambda t: t['lab_d65_2'].update(p02=[-1, 0, 0]),
                     lambda t: t['lab_d65_2'].update(p18=[5, 0, 100]),
                     lambda t: t['lab_d65_2'].update(p03=[50, np.inf, 30])]:
            table = copy.deepcopy(original)
            edit(table)
            f = self.inputs/'edited-table.json'
            f.write_text(json.dumps(table), encoding='utf8')
            asset.update(file=f.name, sha256=c.sha(f))
            with self.assertRaises(ValueError):
                self.evaluate()

    def test_reject_relabelling_and_mixed_sources(self):
        self.case['reference']['role'] = 'film_scan'
        with self.assertRaisesRegex(ValueError, 'requires role synthetic'):
            self.evaluate()
        self.data['evidence'] = 'film_scan'
        self.case['sample']['role'] = 'render'
        with self.assertRaisesRegex(ValueError, 'film'):
            self.evaluate()
        self.data['film'] = dict(stock='test', process='test', paper='test', scanner='test')
        with self.assertRaisesRegex(ValueError, 'fixture evidence mismatch'):
            self.evaluate()

    def test_do_not_pool_different_reference_types(self):
        other = c.parse((self.inputs/'chart.json').read_bytes())['cases'][1]
        self.data['cases'].append(other)
        with self.assertRaisesRegex(ValueError, 'do not pool'):
            self.evaluate()

    def test_bad_provenance_and_paths(self):
        for edit in (dict(file='../image.tif'), dict(file='https://example.invalid/ref.tif'),
                     dict(sha256='deadbeef'), dict(license='unknown'), dict(source=''),
                     dict(colour_space='srgb')):
            bad = copy.deepcopy(self.data)
            bad['cases'][0]['sample'].update(edit)
            with self.subTest(edit=edit), self.assertRaises(ValueError):
                self.evaluate(bad)
        with self.assertRaisesRegex(ValueError, 'duplicate JSON'):
            c.parse(b'{"id":1,"id":2}')
        self.data['cases'].append(dict(self.case, id='copy', illuminant='mock-C'))
        with self.assertRaisesRegex(ValueError, 'reused image'):
            self.evaluate()

    def test_reproducible_outputs_and_no_overwrite(self):
        a, b = self.root/'first', self.root/'second'
        with contextlib.redirect_stdout(io.StringIO()):
            for dst in (a, b):
                c.run(self.inputs/'paired.json', dst)
        for name in ('patches.csv', 'summary.csv', 'report.json'):
            self.assertEqual(c.sha(a/name), c.sha(b/name))
        with self.assertRaisesRegex(ValueError, 'already exists'):
            c.run(self.inputs/'paired.json', a)
        self.case['illuminant'] = 'unknown'
        self.path.write_text(json.dumps(self.data), encoding='utf-8')
        dst = self.root/'invalid'
        with self.assertRaisesRegex(ValueError, 'illuminant'):
            c.run(self.path, dst)
        self.assertFalse(dst.exists())

    @unittest.skipUnless(importlib.util.find_spec('rawpy') and
                         (examples.RAW/'olympus-em1m2-orf/olympus-em1m2-orf.orf').exists(),
                         'optional audited CC0 Olympus ORF + rawpy not installed')
    def test_unpaired_real_chart_is_never_scored(self):
        out = self.root/'real'
        examples.capture(out, 'olympus')
        report, rows = c.evaluate(out/'capture.json')
        self.assertEqual(report['evidence'], 'capture_only')
        self.assertEqual(len(rows), 24)
        self.assertEqual([r['patch'] for r in rows if r['status'] == 'clipped'], ['p13', 'p18'])
        self.assertNotIn('de00', json.dumps([rows, report['summary']]))
        self.assertIsNone(report['audit'][0]['anchor_ev_gap'])
        bad = report['manifest']
        bad['cases'][0]['reference'] = self.case['reference']
        with self.assertRaisesRegex(ValueError, 'unexpected'):
            c.analyze_case(out, bad['cases'][0], 'capture_only', set())

    @unittest.skipUnless(importlib.util.find_spec('rawpy') and
                         (examples.RAW/'fuji-xt4-raf-compressed/fuji-xt4-raf-compressed.raf').exists(),
                         'optional audited CC0 Fuji RAF + rawpy not installed')
    def test_rotated_real_chart(self):
        out = self.root/'fuji'
        examples.capture(out, 'fuji')
        repeat = self.root/'fuji-repeat'
        examples.capture(repeat, 'fuji')
        self.assertEqual(c.sha(out/'fuji.tif'), c.sha(repeat/'fuji.tif'))
        report, rows = c.evaluate(out/'capture.json')
        self.assertEqual(report['evidence'], 'capture_only')
        self.assertEqual([r['patch'] for r in rows if r['status'] == 'clipped'], ['p13', 'p19'])
        self.assertGreater(rows[18]['sample_high'], 0)
        self.assertNotIn('de00', json.dumps([rows, report['summary']]))


if __name__ == '__main__':
    unittest.main()
