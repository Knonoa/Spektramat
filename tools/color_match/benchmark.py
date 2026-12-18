"""Cross-scene holdout sanity check. Known looks on CC0 photographs, not measured film."""
import argparse
import csv
from pathlib import Path
import sys

import numpy as np
import torch

import match
import spectral

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / 'lut'))
import make_look_luts as looks  # noqa: E402

# For each source, the first three OTHER images in cyclic order are references.
SCENES = ('nikon-z6', 'canon-6d', 'sony-a7m3', 'fuji-xt4', 'olympus-em1m2')


def split_tone(x, shadows, highs):
    y = x @ spectral.Y
    mono = y[..., None]
    return ((.8 * x + .2 * mono) * .92 + .04 +
            (1 - mono)**2 * np.asarray(shadows) + mono**1.5 * np.asarray(highs))


LOOKS = {
    'amber': lambda x: split_tone(x, (.045, .005, -.045), (.14, .015, -.19)),
    'blue': lambda x: split_tone(x, (-.075, .015, .080), (-.12, .045, .095)),
    'cross': looks.cross_process,
    'faded': looks.faded_print,
    'bleach': looks.bleach_bypass,
}


def grade(image, fn):
    a = fn(image.reshape(-1, 3).astype(np.float64) / 255.)
    return np.rint(a.clip(0, 1) * 255.).astype(np.uint8).reshape(image.shape)


def mae(actual, target):
    return float(np.abs(actual.clip(0, 1) * 255. - target).mean())


@torch.inference_mode()
def benchmark(args):
    device = 'cuda' if torch.cuda.is_available() else 'cpu'
    if device == 'cpu':
        torch.set_num_threads(min(torch.get_num_threads(), 6))
    if args.out.exists():
        raise FileExistsError(args.out)
    model = match.load_model(args.repo, device)
    basis = spectral.load_basis(args.engine)
    paths = sorted(args.photos.glob('*.png')) if args.png else [args.photos / (s + '.jpg') for s in SCENES]
    if len(paths) < 4:
        raise ValueError('Need at least four distinct scenes')
    labels = [p.stem for p in paths]
    photos = [match.read_rgb(p, 960) for p in paths]
    if len(set(map(match.fingerprint, photos))) != len(paths):
        raise ValueError('Duplicate input photo')
    args.out.mkdir(parents=True)
    rows = []
    for name, fn in LOOKS.items():
        graded = [grade(p, fn) for p in photos]
        refs = []
        for label, image in zip(labels, graded):
            path = args.out / f'{name}-{label}.png'
            match.save_png(path, image / 255.)
            refs.append(path)
        for i, pixels in enumerate(photos):
            # Never read the source's graded counterpart for style estimation or refinement.
            inputs = [refs[(i + j) % len(refs)] for j in (1, 2, 3)]
            source = match.tensor(pixels, device)
            code = pixels.astype(np.float32) / 255.
            singles, single_hybrids = [], []
            for ref in inputs:
                style = match.make_style(model, [ref], device, 960)
                single, _, _ = match.predict(model, source, style)
                if not singles:
                    official = model(source, match.tensor(match.read_rgb(ref, 960), device))['restyled']
                    np.testing.assert_allclose(single, match.array(official), rtol=0, atol=1e-6)
                singles.append(single)
                adj, _ = spectral.refine(single, spectral.spectra(style.colors, basis), basis)
                single_hybrids.append(match.finish(code, adj.apply(single) if adj else single, True, .6))
            profile = match.make_style(model, inputs, device, 960)
            group, _, _ = match.predict(model, source, profile)
            correction, _ = spectral.refine(group, spectral.spectra(profile.colors, basis), basis)
            adjusted = correction.apply(group) if correction is not None else group
            direct, _ = spectral.refine(code, spectral.spectra(profile.colors, basis), basis)
            basic = match.finish(code, direct.apply(code) if direct else code, True, .6)
            reference = graded[i]
            row = dict(look=name, scene=labels[i], unedited=mae(pixels / 255., reference),
                       single_mean=np.mean([mae(x, reference) for x in singles]),
                       three=mae(group, reference), refined=mae(adjusted, reference),
                       light=mae(match.finish(code, group, True, 1.), reference),
                       light60=mae(match.finish(code, group, True, .6), reference),
                       hybrid60=mae(match.finish(code, adjusted, True, .6), reference),
                       single_hybrid60_mean=np.mean([mae(x, reference) for x in single_hybrids]),
                       spectral_only60=mae(basic, reference))
            rows.append(row)
            print(name, labels[i], *(f'{v:.2f}' for v in list(row.values())[2:]))
    with (args.out / 'holdout.csv').open('x', encoding='utf-8', newline='') as f:
        writer = csv.DictWriter(f, fieldnames=list(rows[0]))
        writer.writeheader()
        writer.writerows(rows)
    print('mean', {k: round(np.mean([r[k] for r in rows]).item(), 3) for k in list(rows[0])[2:]})
    for left, right in [('three', 'single_mean'), ('three', 'unedited'), ('refined', 'three'), ('light60', 'unedited'),
                        ('hybrid60', 'unedited'), ('hybrid60', 'light60'),
                        ('hybrid60', 'single_hybrid60_mean'), ('hybrid60', 'spectral_only60')]:
        print(f'{left} better than {right}: {sum(r[left] < r[right] for r in rows)}/{len(rows)}')


if __name__ == '__main__':
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument('--repo', required=True, type=Path)
    p.add_argument('--engine', required=True, type=Path)
    p.add_argument('--photos', type=Path, default=Path('build/testmedia'))
    p.add_argument('--out', required=True, type=Path)
    p.add_argument('--png', action='store_true', help='Use every .png file in the photos directory instead')
    benchmark(p.parse_args())
