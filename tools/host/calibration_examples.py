"""Make offline calibration inputs, not reports. Never fetch or invent a missing reference."""
import argparse
import json
import os
from pathlib import Path

import numpy as np
import tifffile

from calibration import LAB, PATCHES, require, sha, to_lab


ROOT = Path(__file__).resolve().parents[2]
RAW = ROOT.parent/'raw-samples'
# catalog ID, slug, suffix, SHA-256, clockwise quarter turns, expected oriented shape, 6x4 grid
CAPTURES = {
    'olympus': (1993, 'olympus-em1m2-orf', '.orf',
                '0b433019e5fa61548d7eb0eb7bb90894251542c056da72355202382696d0ceb8',
                0, (1956, 2620, 3), [678, 1113, 990, 656]),
    'fuji': (3918, 'fuji-xt4-raf-compressed', '.raf',
             '871836938ffa695f4c41765ddb107c2703ce755f7f3ced7e10f9e04746f1734e',
             1, (3123, 2085, 3), [576, 1500, 888, 596]),
}


def save(path, obj):
    with path.open('x', encoding='utf-8') as f:
        json.dump(obj, f, ensure_ascii=False, allow_nan=False, indent=2)
        f.write('\n')


def asset(path, role, space, source, license_name):
    return dict(role=role, file=path.name, sha256=sha(path), space=space, source=source, license=license_name)


def capture(out, name):
    # With the local OpenMP build, the X-Trans development varied between decodes.
    # Set before loading LibRaw; use this example in a fresh Python process.
    os.environ['OMP_NUM_THREADS'] = '1'
    import rawpy

    entry, slug, ext, digest, turns, shape, grid = CAPTURES[name]
    path = RAW/slug/(slug+ext)
    catalog = RAW/'_catalog'
    entries = json.loads((catalog/'manifest.json').read_text(encoding='utf-8-sig'))
    matches = [r for r in entries if r['slug'] == slug and r['sha256'] == digest]
    require(len(matches) == 1 and sha(path) == digest, f'not the audited RAW: {name}')
    url = matches[0]['url']
    rows = json.loads((catalog/'repository.json').read_text(encoding='utf-8-sig'))['data']
    records = [r for r in rows if digest in r[7] and url in r[7]]
    require(f'/getfile.php/{entry}/' in url and len(records) == 1 and
            'creativecommons.org/publicdomain/zero/1.0/' in records[0][5], 'missing local CC0 record')
    with rawpy.imread(str(path)) as raw:
        wb = raw.camera_whitebalance
        pixels = raw.postprocess(half_size=True, user_flip=0, use_camera_wb=True, use_auto_wb=False,
                                 no_auto_bright=True, adjust_maximum_thr=0, gamma=(1, 1),
                                 output_bps=16, output_color=rawpy.ColorSpace.sRGB)
    pixels = np.ascontiguousarray(np.rot90(pixels, -turns))
    require(pixels.shape == shape, 'different decoder crop; recheck ROI coordinates')
    out.mkdir(parents=True)
    image = out/f'{name}.tif'
    tifffile.imwrite(image, pixels, photometric='rgb', description='calibration:capture_only', metadata=None)
    sample = asset(image, 'capture', 'linear-srgb', f'{url}; RAW SHA-256 {digest}', f'CC0-1.0 (catalog #{entry})')
    setup = (f'rawpy {rawpy.__version__}; LibRaw {rawpy.libraw_version}; half size, flip=0 then CW {90*turns}, '
             f'OMP_NUM_THREADS=1, camera WB {wb}, gamma=1, no auto brightness, adjust_maximum_thr=0; '
             'linear sRGB uint16; no verified illuminant, exposure baseline or independent reference')
    case = dict(id=slug, illuminant='unknown', setup=setup, sample=sample, chart=grid)
    save(out/'capture.json', dict(version=1, evidence='capture_only', cases=[case],
                                  protocol='6x4 panel, manually inspected; digital capture only'))


def synthetic(out):
    """Arbitrary numbers, not published chart values or measurements under real lamps."""
    out.mkdir(parents=True)
    base = np.random.default_rng(20261215).uniform(.04, .65, (24, 3))
    base[:2] = [[.28, .14, .09], [.55, .32, .24]]
    base[18:] = np.array([.80, .55, .35, .18, .09, .03])[:, None]
    pairs, charts = [], []
    for light, gain, bias in [('mock-A', [1, 1, 1], [1.02, .99, 1.01]),
                              ('mock-B', [1.03, 1, .93], [.98, 1.02, 1.05])]:
        reference = base*gain
        sample = reference*bias
        sample[:2, 0] += .02
        # Flat interiors, separated by gutters. The 6x4 grid starts at (20,20), pitch 48.
        def image(values, name, space):
            frame = np.full((232, 328, 3), .012)
            for i, color in enumerate(values):
                y, x = divmod(i, 6)
                frame[26+48*y:62+48*y, 26+48*x:62+48*x] = color
            if space == 'srgb':
                frame = 1.055*frame**(1/2.4)-.055  # fixture values are above the toe
            path = out/f'{light}-{name}.tif'
            tifffile.imwrite(path, np.rint(65535*frame).astype('uint16'), metadata=None,
                             photometric='rgb', description='calibration:synthetic')
            return asset(path, 'synthetic', space, 'Generated numeric fixture', 'Self-generated fixture')

        img = image(sample, 'sample', 'srgb')
        ref = image(reference, 'ref', 'linear-srgb')
        table = out/f'{light}-lab.json'
        save(table, dict(role='synthetic', illuminant=light, chart_id='numeric-24',
                         lab_d65_2=dict(zip(PATCHES, to_lab(reference).tolist()))))
        lab = asset(table, 'synthetic', LAB, 'Generated from mock RGB', 'Self-generated fixture')
        exposure = dict(basis='Fixed mock linear scale', sample_ev=0, reference_ev=0, anchor='p22')
        case = dict(id='chart-'+light, illuminant=light, setup=f'Numeric gains {gain}, bias {bias}',
                    chart=[20, 20, 288, 192], sample=img, exposure=exposure)
        pairs.append(dict(case, reference=ref, checkpoints=[[26, 26], [302, 26], [26, 206], [302, 206]]))
        charts.append(dict(case, chart_id='numeric-24', reference=lab))
    for name, cases in [('paired', pairs), ('chart', charts)]:
        save(out/f'{name}.json', dict(version=1, evidence='synthetic', cases=cases,
                                      protocol='Synthetic test only; not a camera, film or real chart reference'))


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('example', choices=['synthetic', *CAPTURES])
    parser.add_argument('--out', type=Path, required=True, help='new directory for local inputs')
    args = parser.parse_args()
    try:
        if args.example == 'synthetic':
            synthetic(args.out)
        else:
            capture(args.out, args.example)
    except (ValueError, OSError, ImportError) as exc:
        parser.error(str(exc))
    print(args.out)
