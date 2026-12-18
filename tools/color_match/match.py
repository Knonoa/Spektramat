"""Local reference grading via CanonCGT, optional Spektramat refinement and C++ proof."""

import argparse
from dataclasses import dataclass
import hashlib
import io
import json
from pathlib import Path
import subprocess
import tempfile
import sys
from types import SimpleNamespace
from unittest.mock import patch

import numpy as np
from PIL import Image, ImageCms, ImageOps
import torch
from torchvision.models import mobilenet_v2

import spectral

REVISION = '229a7d3ec24af19ea5d97bb136f0317762bb9261'
WEIGHTS = '5630c6dd5ceefa0d36d69ad298a5b87f1260dd02620a60af84cb4e259b4ad362'
PROFILE = 'spektramat/canoncgt-ssl/style-v1'


def load_model(repo, device):
    # --repo must be a trusted checkout, not a style file or user picture directory.
    repo = repo.resolve(strict=True)
    checkpoint = repo / 'pretrained/SSL_updated_251111.pth'
    if hashlib.sha256(checkpoint.read_bytes()).hexdigest() != WEIGHTS:
        raise ValueError('Unexpected SSL weights. See README.zh-CN.md for the tested checkpoint.')
    # Bind the model revision written to match.json to the five imported upstream files.
    # Ignore newline translation on Windows checkouts.
    sources = {
        'models/base.py': 'efd92a2b83dd72b826b43476556a913405262f0034a0669aa335a5447be5d8d7',
        'models/networks/SSL_training.py': '07bc0bb184ad476c9e0d59cae930928a92f7592ef81f872b567d596ee80ee744',
        'models/networks/Estimator/Estimator_blocks.py': '7f9eda2ad1b063eebed4be09141ac067be28c2065c540f52b584c90978d846b7',
        'models/networks/Estimator/Estimator_modules.py': '887106fc5b32ab7aed0062602444c87b0f714da4603d1b3eff3fc618946d8129',
        'utils/util.py': '19955ac157fa2c35a19fae010d368c1776e499f07da7edcab18daab3fe93a93f',
    }
    for name, sha in sources.items():
        if hashlib.sha256((repo / name).read_bytes().replace(b'\r\n', b'\n')).hexdigest() != sha:
            raise ValueError(f'Unexpected CanonCGT source: {name}. Use revision {REVISION}.')
    sys.path.insert(0, str(repo))
    try:
        from models.networks.SSL_training import CanonCGT_SSL
        from models.networks.Estimator import Estimator_blocks
    finally:
        sys.path.pop(0)
    cfg = SimpleNamespace(network=dict(n_points=17, hidden_dim=64, style_token_dim=64, n_attn_module=3,
                                      n_enc_block=[2]*3, n_dec_block=[2]*3, n_enc_heads=[4]*3, n_dec_heads=[1]*3))
    # The SSL state already includes all backbone weights. Don't download ImageNet weights.
    with patch.object(Estimator_blocks, 'mobilenet_v2', lambda weights: mobilenet_v2(weights=None)):
        model = CanonCGT_SSL(cfg)
    state = torch.load(checkpoint, map_location='cpu', weights_only=True)
    model.load_state_dict(state['model_state_dict'], strict=True)
    return model.eval().to(device)


def check_png(path):
    # Pillow may silently discard cICP. Inspect chunk headers up to the first IDAT,
    # where colour metadata must already have been declared. Never search compressed pixels.
    with path.open('rb') as f:
        if f.read(33)[24:25] != b'\x08':
            raise ValueError(f'{path.name}: only 8-bit PNG is supported')
        for _ in range(4096):
            header = f.read(8)
            if len(header) != 8:
                break
            size, tag = int.from_bytes(header[:4], 'big'), header[4:]
            if tag == b'IDAT':
                return
            if tag == b'cICP':
                if size != 4 or f.read(4) != bytes((1, 13, 0, 1)):
                    raise ValueError(f'{path.name}: please export SDR sRGB first')
                size = 0
            f.seek(size + 4, 1)  # payload and CRC
    raise ValueError(f'{path.name}: invalid or excessive PNG metadata')


def read_rgb(path, edge):
    """SDR proxy in display-encoded sRGB, no EXIF or GPS in the output."""
    with Image.open(path, formats=('PNG', 'JPEG')) as im:
        if min(im.size) < 16 or im.width * im.height > 64_000_000 or getattr(im, 'n_frames', 1) != 1:
            raise ValueError(f'{path.name}: expected one 16px+ photo, up to 64 MP')
        if im.mode not in ('RGB', 'L') or 'transparency' in im.info:
            raise ValueError(f'{path.name}: flatten transparency and convert to 8-bit RGB first')
        if im.format == 'PNG':
            check_png(path)
        info = im.info
        xmp = info.get('xmp', b'')
        if 'gainmap' in str(xmp).lower() or 'hdrgm' in str(xmp).lower() or 'mp' in info:
            raise ValueError(f'{path.name}: please export SDR sRGB first')
        profile = info.get('icc_profile')
        if not profile and 'srgb' not in info:
            chroma = info.get('chromaticity')
            srgb = [.3127, .329, .64, .33, .30, .60, .15, .06]
            if (abs(info.get('gamma', .45455) - .45455) > .01 or
                    (chroma is not None and not np.allclose(chroma, srgb, atol=.001)) or
                    im.getexif().get_ifd(0x8769).get(0xA001, 1) != 1):
                raise ValueError(f'{path.name}: convert to sRGB or embed a valid ICC profile')
        img = ImageOps.exif_transpose(im)
        if profile:
            img = ImageCms.profileToProfile(img, ImageCms.ImageCmsProfile(io.BytesIO(profile)),
                                            ImageCms.createProfile('sRGB'), outputMode='RGB')
        if edge:
            img.thumbnail((edge, edge), Image.Resampling.LANCZOS)
        if min(img.size) < 16:
            raise ValueError(f'{path.name}: proxy too narrow')
        return np.asarray(img.convert('RGB'), dtype=np.uint8).copy()


def fingerprint(pixels):
    h = hashlib.sha256(str(pixels.shape).encode('ascii'))
    h.update(pixels.tobytes())
    return h.hexdigest()


def tensor(pixels, device):
    return torch.from_numpy(pixels).permute(2, 0, 1)[None].to(device, torch.float32).div_(255.)


def array(t):
    a = t[0].permute(1, 2, 0).contiguous().cpu().numpy()
    if not np.isfinite(a).all():
        raise ValueError('Non-finite model output')
    return a


def save_png(path, code):
    Image.fromarray(np.rint(np.clip(code, 0, 1) * 255).astype(np.uint8)).save(path)


@dataclass
class Style:
    token: np.ndarray
    colors: np.ndarray
    count: int
    min_cosine: float | None

    def serialize(self):
        return dict(format=PROFILE, weights_sha256=WEIGHTS, vector=self.token.tolist(),
                    zones_linear_srgb=self.colors.tolist(), references=self.count, min_cosine=self.min_cosine)

    @classmethod
    def load(cls, path):
        if path.stat().st_size > 16384:
            raise ValueError('Style exceeds 16 KiB')
        data = json.loads(path.read_text(encoding='utf-8'))
        if not isinstance(data, dict) or data.get('format') != PROFILE or data.get('weights_sha256') != WEIGHTS:
            raise ValueError('Incompatible style or model version')
        v = np.asarray(data['vector'], np.float32)
        colors = np.asarray(data['zones_linear_srgb'], np.float32)
        count, sim = data['references'], data['min_cosine']
        similarity_ok = sim is None if count == 1 else type(sim) in (int, float) and -1 <= sim <= 1
        if (v.shape != (64,) or not np.isclose(np.linalg.norm(v), 1, atol=1e-5) or
                colors.shape != (3, 3) or not ((colors >= 0) & (colors <= 1)).all() or
                np.any(colors.max(axis=1) < 1/3 - 1e-5) or type(count) is not int or not 1 <= count <= 12 or
                not similarity_ok):
            raise ValueError('Invalid reference style')
        return cls(v, colors, count, sim)


def merge(records):
    rows = [records[k] for k in sorted(records)]  # deterministic, one vote per distinct image
    if not 1 <= len(rows) <= 12:
        raise ValueError('Expected 1–12 distinct references')
    vectors, colors = map(np.stack, zip(*rows))
    if not np.allclose(np.linalg.norm(vectors, axis=1), 1., atol=1e-5):
        raise ValueError('Invalid style encoding')
    sim = None
    token = vectors[0]
    if len(rows) > 1:
        sims = (vectors @ vectors.T)[np.tril_indices(len(rows), k=-1)]
        sim = float(sims.min().clip(-1, 1))
        center = vectors.mean(axis=0)
        norm = np.linalg.norm(center)
        if norm < .1:
            raise ValueError('Style vectors cancel each other. Choose more consistent references.')
        token = center / norm
    return Style(token, colors.mean(axis=0), len(rows), sim)


def make_style(model, paths, device, edge):
    if not 1 <= len(paths) <= 12:
        raise ValueError('Choose between 1 and 12 references')
    records = {}
    for path in paths:
        pixels = read_rgb(path, edge)
        key = fingerprint(pixels)
        if key in records:
            continue
        colors = spectral.zones(spectral.probes(pixels.astype(np.float32) / 255))
        vector = model.Embedding_Net(tensor(pixels, device))[0].cpu().numpy()
        records[key] = (vector, colors)
    return merge(records)


def predict(model, source, style):
    first = model.Canonicalizer(source, condition=model.Embedding_Net(source))
    target = torch.from_numpy(style.token)[None].to(source.device)
    second = model.Restyler(first['result'], condition=target)
    return array(second['result']), first['LUT'], second['LUT']


def identity(size, device):
    axis = torch.linspace(0, 1, size, device=device)
    b, g, r = torch.meshgrid(axis, axis, axis, indexing='ij')
    return torch.stack((r, g, b)).reshape(1, 3, size * size, size)


def compose(model, first, second, size):
    grid = identity(size, first.device)
    # Match CanonCGT's border sampling; don't clip the second LUT before interpolation.
    mid = model.TrilinearInterpolation(grid, first)
    return array(model.TrilinearInterpolation(mid, second)).reshape(-1, 3)


def finish(source, grade, keep_light, strength):
    """Same point transform for the photograph and the RGB lattice."""
    if not 0 <= strength <= 1:
        raise ValueError('Strength must be 0..1')
    if strength == 0:
        return source.copy()
    if not keep_light and strength == 1:
        return grade
    rgb = spectral.decode(grade)
    base = spectral.decode(source)
    if keep_light:
        # Fix linear Y, preserve hue by scaling chroma back towards the neutral axis.
        y = (base @ spectral.Y)[..., None]
        old = (rgb @ spectral.Y)[..., None]
        delta = (rgb - old) * ((y + .006) / (old + .006))
        to_white = (1 - y) / np.maximum(delta.max(axis=-1, keepdims=True), 1e-12)
        to_black = y / np.maximum(-delta.min(axis=-1, keepdims=True), 1e-12)
        rgb = y + delta * np.minimum(np.minimum(to_white, to_black), 1).clip(0, 1)
    return spectral.encode(base + strength * (rgb - base))


def write_cube(path, values, size):
    if values.shape != (size**3, 3) or not np.isfinite(values).all() or np.abs(values).max() > 1e10:
        raise ValueError('Invalid cube values')
    with path.open('x', encoding='ascii', newline='\n') as f:
        f.write(f'TITLE "Spektramat Reference Match"\nLUT_3D_SIZE {size}\nDOMAIN_MIN 0 0 0\nDOMAIN_MAX 1 1 1\n')
        np.savetxt(f, values, fmt='%.8f')
    if path.stat().st_size > 16 << 20:
        raise ValueError('Cube larger than 16 MiB')


def engine_proof(checker, path, code, target):
    raw = spectral.native(checker, '--cube', path, code.astype('<f4', copy=False).tobytes())
    actual = np.frombuffer(raw, '<f4').reshape(code.shape)
    if not np.isfinite(actual).all():
        raise ValueError('Non-finite engine result')
    error = np.abs(actual - target.clip(0, 1)) * 255
    return actual, dict(pixels=int(code.size // 3), mae=float(error.mean()), p95=float(np.quantile(error, .95)),
                        max=float(error.max()))


def save_json(path, data):
    path.write_text(json.dumps(data, ensure_ascii=False, allow_nan=False, indent=2) + '\n', encoding='utf-8')


@torch.inference_mode()
def analyze(model, args, device):
    notes = []
    style = Style.load(args.style) if args.style else make_style(model, args.refs, device, args.max_edge)
    if args.refs and len(args.refs) != style.count:
        notes.append('Repeated reference proxies were counted only once.')
    if style.min_cosine is not None and style.min_cosine < 0:
        notes.append('Some style vectors point in opposite directions. Compare with single references.')
    pixels = read_rgb(args.source, args.max_edge)
    code = pixels.astype(np.float32) / 255
    prediction, first, second = predict(model, tensor(pixels, device), style)
    cube = compose(model, first, second, args.size)
    basis = None
    report = dict(model='CanonCGT_SSL', upstream=REVISION, weights_sha256=WEIGHTS, device=device,
                  proxy_pixels_sha256=fingerprint(pixels), width=pixels.shape[1], height=pixels.shape[0],
                  max_edge=args.max_edge, cube_size=args.size, references=style.count,
                  min_cosine=style.min_cosine, spectral_refinement=False, warnings=notes)
    original = prediction
    if args.engine:
        basis = spectral.load_basis(args.engine)
        target = spectral.spectra(style.colors, basis)
        if args.refine:
            correction, warning = spectral.refine(prediction, target, basis)
            if warning:
                notes.append(warning)
            if correction is not None:
                prediction = correction.apply(prediction)
                cube = correction.apply(cube)
                report.update(spectral_refinement=True, knots=correction.knots.tolist(),
                              log_gains=correction.gains.tolist())
    lattice = array(identity(args.size, first.device)).reshape(-1, 3)
    return Draft(code, original, prediction, lattice, cube, style, report, basis, args.engine, args.source)


@dataclass
class Draft:
    source: np.ndarray
    network: np.ndarray
    prediction: np.ndarray
    lattice: np.ndarray
    cube: np.ndarray
    style: Style
    report: dict
    basis: np.ndarray | None
    engine: Path | None
    path: Path

    def preview(self, keep_light, strength):
        return finish(self.source, self.prediction, keep_light, strength)

    def export(self, folder, keep_light, strength, full=False):
        if folder.exists():
            raise FileExistsError(folder)
        folder.parent.mkdir(parents=True, exist_ok=True)
        with tempfile.TemporaryDirectory(dir=folder.parent, prefix='.match-') as staging:
            # Avoid publishing a half-written result if the native check or disk write fails.
            work = Path(staging) / 'out'
            work.mkdir()
            report = write_results(work, self, keep_light, strength, full)
            if folder.exists():
                raise FileExistsError(folder)
            work.rename(folder)
        return report


def export_full(out, draft):
    if not draft.engine:
        raise ValueError('Full resolution requires --engine')
    pixels = read_rgb(draft.path, None)
    proxy = Image.fromarray(pixels)
    proxy.thumbnail((draft.report['max_edge'],) * 2, Image.Resampling.LANCZOS)
    if fingerprint(np.asarray(proxy)) != draft.report['proxy_pixels_sha256']:
        raise ValueError('The source changed after analysis. Please re-analyze the original.')
    raw = spectral.native(draft.engine, '--rgb8', out / 'match.cube', memoryview(pixels).cast('B'))
    h, w, _ = pixels.shape
    if len(raw) != w * h * 3:
        raise ValueError('Incomplete full-size image')
    profile = ImageCms.ImageCmsProfile(ImageCms.createProfile('sRGB')).tobytes()
    Image.frombytes('RGB', (w, h), raw).save(out / 'full.png', icc_profile=profile)
    return [w, h]


def write_results(out, draft, keep_light, strength, full):
    report = dict(draft.report, keep_light=keep_light, strength=strength)
    code, original, basis = draft.source, draft.network, draft.basis
    prediction = draft.preview(keep_light, strength)
    cube = finish(draft.lattice, draft.cube, keep_light, strength)
    if draft.engine:
        curves = [spectral.spectra(draft.style.colors, basis)]
        for rgb in (code, original, prediction):
            curves.append(spectral.spectra(spectral.zones(spectral.probes(rgb)), basis))
    write_cube(out / 'match.cube', cube, report['cube_size'])
    if draft.engine:
        actual, metrics = engine_proof(draft.engine, out / 'match.cube', code, prediction)
        report.update(engine_srgb_error_x255=metrics, engine_asset_sha256=spectral.ENGINE_HASH)
        save_png(out / 'engine.png', actual)
        header = ['nm'] + [f'{group}_{zone}' for group in ['reference', 'source', 'network', 'result']
                           for zone in ['shadow', 'mid', 'high']]
        np.savetxt(out / 'relative.csv', np.column_stack([np.arange(380, 781, 5), *[s.T for s in curves]]),
                   fmt='%.8g', delimiter=',', header=','.join(header), comments='')
    if report['spectral_refinement'] or keep_light or strength != 1:
        save_png(out / 'network.png', original)
    if full:
        report['full_size'] = export_full(out, draft)
    save_png(out / 'result.png', prediction)
    save_json(out / 'style.json', draft.style.serialize())
    save_json(out / 'match.json', report)
    return report


def run(model, args, device):
    return analyze(model, args, device).export(args.out, args.keep_light, args.strength, args.full)


def main():
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument('--repo', required=True, type=Path, help='Trusted CanonCGT checkout with pretrained/SSL_updated_251111.pth')
    p.add_argument('--source', required=True, type=Path)
    refs = p.add_mutually_exclusive_group(required=True)
    refs.add_argument('--refs', nargs='+', type=Path)
    refs.add_argument('--style', type=Path, help='Reuse a previously generated style.json, not a fixed LUT')
    p.add_argument('--out', required=True, type=Path, help='New directory')
    p.add_argument('--size', type=int, default=33, choices=[33, 65])
    p.add_argument('--max-edge', type=int, default=960)
    p.add_argument('--device', choices=['auto', 'cpu', 'cuda'], default='auto')
    p.add_argument('--engine', type=Path, help='Optional trusted verify_lut executable')
    p.add_argument('--refine', action='store_true', help='Experimental relative-spectrum fit; requires --engine')
    p.add_argument('--keep-light', action='store_true', help='Keep linear sRGB luminance of the source')
    p.add_argument('--strength', type=float, default=1., help='Blend in linear light from 0 (original) to 1 (full)')
    p.add_argument('--full', action='store_true', help='Apply the exported cube at source size with --engine')
    args = p.parse_args()
    if not 0 <= args.strength <= 1:
        p.error('--strength must be between 0 and 1')
    if not 224 <= args.max_edge <= 2048 or (args.refs and len(args.refs) > 12):
        p.error('Use --max-edge 224..2048 and 1..12 references')
    if args.out.exists():
        p.error('Choose a new output directory; existing files are never replaced')
    if (args.refine or args.full) and not args.engine:
        p.error('--refine and --full require --engine')
    device = args.device if args.device != 'auto' else 'cuda' if torch.cuda.is_available() else 'cpu'
    if device == 'cpu':
        torch.set_num_threads(min(torch.get_num_threads(), 6))
    try:
        if args.engine:
            args.engine = args.engine.resolve(strict=True)
        report = run(load_model(args.repo, device), args, device)
    except (OSError, RuntimeError, ValueError, TypeError, KeyError, ImportError, ImageCms.PyCMSError,
            subprocess.CalledProcessError) as e:
        p.error(str(e))
    print(json.dumps(report, indent=2))


if __name__ == '__main__':
    main()
