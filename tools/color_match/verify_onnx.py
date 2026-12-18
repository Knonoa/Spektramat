"""Check the Android CanonCGT contract against the original PyTorch SSL model on CPU."""

import argparse
import json
from pathlib import Path
from time import perf_counter

import export_onnx as ex  # Windows C++ runtime fix must precede the native imports
import match
import numpy as np
import onnx
import onnxruntime as ort
from PIL import Image
import torch
from torch.utils.flop_counter import FlopCounterMode


def pattern(width, height, cool=False):
    """Non-square synthetic RGB8 with gradients, edges and saturated regions; no photos to share."""
    y, x = np.mgrid[:height, :width]
    bands = ((x // 17 + y // 13) % 2) * .17
    u, v = x / (width - 1), y / (height - 1)
    rgb = np.stack([1.1*u - .12 + bands, .84*v + .08*np.sin(19*u) + bands,
                    .5 + .36*np.cos(11*v + 4*u) - bands], axis=-1)
    if cool:
        rgb = rgb[..., [2, 1, 0]] * [.77, .96, 1.04] + [.01, .05, .1]
    return np.rint(np.clip(rgb, 0, 1) * 255).astype(np.uint8)


def resize(rgb):
    """Mobile half-pixel bilinear reference, HWC float32 -> NCHW, no quantization."""
    def axis(n):
        pos = np.clip((np.arange(224, dtype=np.float32) + .5) * np.float32(n / 224) - .5, 0, n-1)
        lo = pos.astype(np.intp)
        return lo, np.minimum(lo+1, n-1), pos - lo.astype(np.float32)

    x0, x1, u = axis(rgb.shape[1])
    y0, y1, v = axis(rgb.shape[0])
    rows = rgb[:, x0] * (1-u[:, None]) + rgb[:, x1] * u[:, None]
    result = rows[y0] * (1-v[:, None, None]) + rows[y1] * v[:, None, None]
    return np.ascontiguousarray(result.transpose(2, 0, 1)[None])


def sample(rgb, lut):
    """Independent trilinear sampler for interleaved red-fastest LUTs. Clamp coordinates only."""
    pos = rgb.clip(0, 1) * 16
    base = np.minimum(pos.astype(np.int32), 15)
    frac = pos - base.astype(np.float32)
    start = (base[..., 2] * 17 + base[..., 1]) * 17 + base[..., 0]
    result = np.zeros_like(rgb)
    for b in (0, 1):
        for g in (0, 1):
            for r in (0, 1):
                w = ((frac[..., 0] if r else 1 - frac[..., 0]) *
                     (frac[..., 1] if g else 1 - frac[..., 1]) *
                     (frac[..., 2] if b else 1 - frac[..., 2]))
                result += lut[0, start + b*289 + g*17 + r] * w[..., None]
    return result


def load_sessions(out, threads, no_arena=False):
    manifest = json.loads((out / 'manifest.json').read_text(encoding='utf-8'))
    expected = dict(format=ex.FORMAT, revision=match.REVISION, weights_sha256=match.WEIGHTS,
                    opset=ex.OPSET, dtype='float32', license='Apache-2.0')
    if any(manifest.get(k) != v for k, v in expected.items()):
        raise ValueError('Unexpected manifest or checkpoint')
    if (ex.sha((out / 'LICENSE.txt').read_bytes()) != ex.LICENSE_SHA or
            (out / 'NOTICE.txt').read_text(encoding='utf-8') != ex.NOTICE):
        raise ValueError('Incomplete distribution notices')
    sessions = {}
    opts = ex.session_options(threads)
    opts.enable_cpu_mem_arena = not no_arena
    for name, (inputs, outputs) in ex.SIGNATURES.items():
        file = out / f'{name}.onnx'
        data = file.read_bytes()
        info = dict(file=file.name, bytes=len(data), sha256=ex.sha(data), inputs=inputs, outputs=outputs)
        if info != manifest['models'][name]:
            raise ValueError(f'Manifest mismatch: {file}')
        ex.check_graph(onnx.load_from_string(data), name)
        sessions[name] = ort.InferenceSession(data, opts, providers=['CPUExecutionProvider'])
    return sessions, manifest['models']


def golden(model, source, refs):
    """The original networks do their own resize and grid_sample. No exported wrappers here."""
    src, ref = match.tensor(source, 'cpu'), match.tensor(refs[0], 'cpu')
    encoder = model.Embedding_Net
    records = {}
    for pixels in refs:
        key = match.fingerprint(pixels)
        if key not in records:
            token = encoder(match.tensor(pixels, 'cpu'))[0].numpy()
            records[key] = (token, np.zeros((3, 3)))  # merge uses no colour input for tokens
    target = match.merge(records).token[None]
    source_token = encoder(src)
    first = model.Canonicalizer(src, condition=source_token)
    second = model.Restyler(first['result'], condition=torch.from_numpy(target))

    def pack(lut):
        return lut[0].permute(1, 2, 3, 0).numpy().reshape(1, -1, 3)

    return dict(source=encoder.downsample(src).numpy(), reference=encoder.downsample(ref).numpy(),
                source_embedding=source_token.numpy(), reference_embedding=target,
                canonicalizer=pack(first['LUT']), canonical_image=model.Restyler.downsample(first['result']).numpy(),
                restyler=pack(second['LUT']), result=match.array(second['result']),
                cube33=match.compose(model, first['LUT'], second['LUT'], 33))


def check_case(model, sessions, source, refs):
    gold = golden(model, source, refs)
    errors = {}

    def check(key, actual, expected, atol=1e-4):
        if actual.shape != expected.shape or not np.isfinite(actual).all() or not np.isfinite(expected).all():
            raise ValueError(f'{key}: invalid shape or non-finite values')
        delta = np.abs(actual - expected)
        errors[key] = dict(max=float(delta.max()), mae=float(delta.mean()))
        if delta.max() > atol:
            raise ValueError(f'{key}: {errors[key]} exceeds max abs {atol}')

    def run(name, **feed):
        return sessions[name].run(None, feed)[0]

    # Feed exact torch tensors to isolate errors inside each graph from host math.
    for name, input_key, style_key in [('canonicalizer', 'source', 'source_embedding'),
                                       ('restyler', 'canonical_image', 'reference_embedding')]:
        check(name + '_isolated', run(name, image=gold[input_key], style=gold[style_key]), gold[name])

    # End to end: no PyTorch intermediate values are fed into this path.
    rgb = source.astype(np.float32) / 255
    src = resize(rgb)
    check('source', src, gold['source'], 2e-6)
    source_token = run('embedding', image=src)
    check('source_embedding', source_token, gold['source_embedding'])
    records = {}
    for i, pixels in enumerate(refs):
        key = match.fingerprint(pixels)
        if key in records:
            continue
        image = resize(pixels.astype(np.float32) / 255)
        if i == 0:
            check('reference', image, gold['reference'], 2e-6)
        records[key] = run('embedding', image=image)
    target = np.mean([records[k] for k in sorted(records)], axis=0)
    if len(records) > 1:
        norm = np.linalg.norm(target)
        if norm < .1:
            raise ValueError('Incompatible references')
        target /= norm
    check('reference_embedding', target, gold['reference_embedding'])
    first = run('canonicalizer', image=src, style=source_token)
    check('canonicalizer', first, gold['canonicalizer'])
    mid = sample(rgb, first)
    canonical = resize(mid)
    check('canonical_image', canonical, gold['canonical_image'])
    second = run('restyler', image=canonical, style=target)
    check('restyler', second, gold['restyler'])
    result = sample(mid, second)
    check('result', result, gold['result'])
    b, g, r = np.indices((33, 33, 33), dtype=np.float32)
    grid = np.stack([r, g, b], axis=-1).reshape(-1, 3) / 32
    check('cube33', sample(sample(grid, first), second), gold['cube33'])
    # Negative control: resize then apply LUT1, instead of applying it before resize.
    wrong = sample(src[0].transpose(1, 2, 0), first).transpose(2, 0, 1)[None]
    wrong_lut = run('restyler', image=wrong, style=target)
    drift = np.abs(sample(mid, wrong_lut) - gold['result'])
    clipped_lut = run('restyler', image=resize(mid.clip(0, 1)), style=target)
    clipped = np.abs(sample(mid, clipped_lut) - gold['result'])
    return gold, dict(source_shape=list(source.shape), distinct_references=len(records), errors=errors,
                      mid_range=[float(mid.min()), float(mid.max())],
                      clipped_mid_error=dict(result_max=float(clipped.max()), result_mae=float(clipped.mean())),
                      resize_first_error=dict(canonical_image_max=float(np.abs(wrong - canonical).max()),
                                              result_max=float(drift.max()), result_mae=float(drift.mean())))


def write_fixtures(out, source, reference, gold, models):
    out.mkdir(parents=True, exist_ok=True)
    if any(out.iterdir()):
        raise FileExistsError(f'Choose an empty fixture directory: {out}')
    files = {}
    for key, array in {'source.png': source, 'reference.png': reference}.items():
        with (out / key).open('xb') as f:
            Image.fromarray(array).save(f, format='PNG')
        files[key] = dict(shape=list(array.shape), sha256=ex.sha((out / key).read_bytes()))
    for name, array in gold.items():
        key = f'{name}.f32'
        data = array.astype('<f4', copy=False).tobytes(order='C')
        with (out / key).open('xb') as f:
            f.write(data)
        files[key] = dict(shape=list(array.shape), sha256=ex.sha(data))
    meta = dict(format=ex.FORMAT, source='PyTorch CPU, synthetic SDR sRGB; raw little-endian FP32, row-major',
                torch=torch.__version__, weights_sha256=match.WEIGHTS, files=files,
                model_sha256={k: v['sha256'] for k, v in models.items()})
    with (out / 'fixtures.json').open('x', encoding='utf-8') as f:
        json.dump(meta, f, indent=2)
    print(f'PyTorch fixtures: {out.resolve()}', flush=True)


def bench(model, sessions, gold, runs):
    def timings(fn):
        fn()  # warm the session/allocator
        times = []
        for _ in range(runs):
            start = perf_counter()
            fn()
            times.append(1000 * (perf_counter() - start))
        return dict(median_ms=float(np.median(times)), p95_ms=float(np.percentile(times, 95)))

    stats = {}
    for name, net, keys in [('embedding', ex.Embedding(model.Embedding_Net), ['source']),
                            ('canonicalizer', ex.Estimator(model.Canonicalizer), ['source', 'source_embedding']),
                            ('restyler', ex.Estimator(model.Restyler), ['canonical_image', 'reference_embedding'])]:
        arrays = [np.ascontiguousarray(gold[k]) for k in keys]
        args = tuple(map(torch.from_numpy, arrays))
        feed = dict(zip(ex.SIGNATURES[name][0], arrays))
        with FlopCounterMode(display=False) as count:
            net(*args)
        stats[name] = dict(conv_matmul_macs=count.get_total_flops() // 2,
                           torch=timings(lambda: net(*args)), ort=timings(lambda: sessions[name].run(None, feed)))
    return stats


@torch.no_grad()
def main():
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument('--repo', type=Path, default=ex.REPO)
    p.add_argument('--models', type=Path, default=ex.OUT)
    p.add_argument('--fixtures', type=Path, help='Write synthetic Android golden files to an empty directory')
    p.add_argument('--examples', type=Path, help='Also test local ColorMatch/examples photos, not saved in fixtures')
    p.add_argument('--report', type=Path, help='Write metrics to a new JSON file')
    p.add_argument('--threads', type=int, default=3)
    p.add_argument('--no-arena', action='store_true', help='Disable the ORT CPU arena as on the Android backend')
    p.add_argument('--runs', type=int, default=5, help='Warm runs per graph, 0 skips timing')
    args = p.parse_args()
    if args.runs < 0 or args.threads < 1:
        p.error('Expected runs >= 0 and threads >= 1')
    torch.set_num_threads(args.threads)
    model = match.load_model(args.repo, 'cpu')
    sessions, models = load_sessions(args.models, args.threads, args.no_arena)
    report = dict(torch=torch.__version__, onnx=onnx.__version__, onnxruntime=ort.__version__,
                  provider='CPUExecutionProvider', threads=args.threads, cpu_arena=not args.no_arena,
                  runs=args.runs, models=models, cases={})
    source, ref = pattern(379, 257), pattern(199, 311, cool=True)
    gold, report['cases']['synthetic'] = check_case(model, sessions, source, [ref])
    if args.fixtures:
        write_fixtures(args.fixtures, source, ref, gold, models)
    if args.examples:
        photos = sorted((args.examples / 'validation').glob('blue-*.png'))
        if len(photos) != 3:
            raise ValueError('Expected three validation/blue-*.png photos')
        fresh = match.read_rgb(args.examples / 'fresh/xiaomi-mi8-dng.png', 960)
        refs = [match.read_rgb(path, 960) for path in photos]
        for key, image, targets in [('portrait', refs[0], [fresh]), ('multi', fresh, refs + [refs[0]])]:
            _, report['cases'][key] = check_case(model, sessions, image, targets)
    if args.runs:
        report['timing'] = bench(model, sessions, gold, args.runs)
    text = json.dumps(report, indent=2, allow_nan=False)
    if args.report:
        with args.report.open('x', encoding='utf-8') as f:
            f.write(text + '\n')
    print(text)


if __name__ == '__main__':
    main()
