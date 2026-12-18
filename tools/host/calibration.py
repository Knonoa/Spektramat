"""Offline patch measurements. No renderer, registration, fitting or exposure compensation."""
from __future__ import annotations

import argparse
import csv
import hashlib
import json
import math
import platform
import re
import struct
import sys
import zlib
from pathlib import Path

import numpy as np
import scipy
import skimage
import tifffile
from skimage.color import deltaE_ciede2000, rgb2xyz, xyz2lab
from skimage.feature import match_template


# Only the exact profiles from engine/src/main/assets/icc. Never guess from an ICC name.
PROFILES = {
    'srgb': '8a0d8b41fda33dcf6cbd2b3270cf7436b6f52b80e23999f50e5ca54e3dac9726',
    'linear-srgb': '195b1d0f04512c8cea0482b55d8883c154994c8e2b70d3602969eca9473534c0',
}
ROLES = {  # sample, reference; evidence classes never share a run
    'capture_only': ('capture', None),
    'measured_chart': ('capture', 'measured_chart'),
    'film_scan': ('render', 'film_scan'),
    'simulation': ('render', 'simulation'),
    'synthetic': ('synthetic', 'synthetic'),
}
GROUPS = ('gray', 'skin', 'other')
PATCHES = {f'p{i:02}': 'skin' if i <= 2 else 'gray' if i >= 19 else 'other' for i in range(1, 25)}
LAB = 'lab-d65-2'
RGB_TO_XYZ = rgb2xyz(np.eye(3))  # rows = linear sRGB primaries; same matrix as skimage.rgb2lab
LIMITS = dict(min_joint_fraction=.95, max_lab_radius95=12., max_quadrant_shift=3.,
              min_patch_fraction=.75, min_gray_span=20.,
              max_declared_ev_gap=.10, max_gray_ev_gap=.50, min_anchor_y=.04, max_anchor_y=.65,
              max_anchor_chroma=15., min_correlation=.8, min_peak_gap=.03, max_shift_px=1)


def require(condition, message):
    if not condition:
        raise ValueError(message)


def unique_object(items):
    result = {}
    for key, value in items:
        require(key not in result, f'duplicate JSON key: {key}')
        result[key] = value
    return result


def parse(data):
    return json.loads(data.decode('utf-8-sig'), object_pairs_hook=unique_object)


def fields(obj, names):
    require(isinstance(obj, dict), f'expected object with fields: {names}')
    diff = set(names.split()) ^ obj.keys()
    require(not diff, f'missing or unexpected fields: {sorted(diff)}')


def text(value, key):
    require(isinstance(value, str) and value.strip().lower() not in
            ('', 'unknown', 'none', 'n/a', 'tbd', 'todo', '?'), f'{key}: missing information')


def label(value):
    require(isinstance(value, str) and re.fullmatch(r'[A-Za-z0-9][A-Za-z0-9_.-]{0,79}', value),
            f'invalid id/illuminant: {value!r}')
    return value


def number(value, low, high):
    return type(value) in (float, int) and low <= value <= high


def coords(values, size):
    require(isinstance(values, list) and len(values) == size and all(type(v) is int for v in values),
            f'expected {size} integer coordinates')
    return values


def sha(path):
    with path.open('rb') as stream:
        return hashlib.file_digest(stream, 'sha256').hexdigest()


def read_image(stream, asset, evidence):
    space = asset['space']
    require(space in PROFILES, 'declare srgb or linear-srgb; convert other profiles first')
    with tifffile.TiffFile(stream) as tif:
        require(len(tif.pages) == 1, 'expected single TIFF page')
        page = tif.pages[0]
        tags = page.tags
        require(not page.subifds and 50706 not in tags and not page.is_reduced and
                page.photometric == 2 and page.planarconfig == 1 and page.axes == 'YXS' and
                page.samplesperpixel == 3 and not page.extrasamples, 'expected full RGB TIFF, no alpha/DNG')
        require(all(len(tags.getall(t, [])) <= 1 for t in (270, 274, 34675)), 'duplicate image metadata')
        require(tags.valueof(274, 1) == 1, 'bake orientation before selecting ROIs')
        require(page.compression in (1, 5, 8, 32946), 'use lossless raw/LZW/Deflate TIFF')
        require(page.dtype in (np.uint8, np.uint16, np.float32) and
                page.bitspersample == page.dtype.itemsize * 8, 'use full-range uint8/uint16 or float32')
        require(not any(t in tags for t in (301, 318, 319, 342, 532, 34665, 40961)),
                'ambiguous TIFF transfer, white point or primaries; convert first')
        profile = None
        if 34675 in tags:
            icc = tags.valueof(34675)
            require(isinstance(icc, bytes), 'malformed ICC')
            profile = hashlib.sha256(icc).hexdigest()
            require(profile == PROFILES[space], 'unknown or conflicting ICC; convert to declared sRGB first')
        desc = page.description or ''
        if desc.startswith('Spektramat;'):
            require(asset['role'] != 'film_scan', 'Spektramat export is not a physical scan reference')
            cctf = 'true' if space == 'srgb' else 'false'
            require(desc.startswith(f'Spektramat; sRGB; CCTF={cctf};'), 'conflicting Spektramat CCTF')
        if desc.startswith('calibration:'):
            require(desc == 'calibration:' + evidence, 'fixture evidence mismatch')
        require(all(off > 0 and n > 0 and off+n <= tif.filehandle.size
                    for off, n in zip(page.dataoffsets, page.databytecounts, strict=True)),
                'truncated or sparse TIFF')
        pixels = page.asarray()
    if pixels.dtype.kind == 'f':
        require(0 <= pixels.min() and pixels.max() <= 1, 'non-finite or out of [0,1] SDR image')
    return pixels, dict(shape=list(pixels.shape), dtype=str(pixels.dtype), icc_sha256=profile)


def load(root, asset, role, case, seen, evidence):
    fields(asset, 'role file sha256 space source license')
    require(asset['role'] == role, f'evidence requires role {role}')
    for key in ('source', 'license', 'file'):
        text(asset[key], key)
    name = Path(asset['file'])
    require(not name.anchor and '..' not in name.parts and ':' not in str(name), 'use local relative files')
    path = (root / name).resolve()
    require(path.is_relative_to(root) and path.is_file(), f'missing or external file: {name}')
    space = asset['space']
    require(isinstance(space, str), 'space must be explicit')
    with path.open('rb') as stream:
        digest = hashlib.file_digest(stream, 'sha256').hexdigest()
        require(digest == asset['sha256'], f'SHA-256 mismatch: {name}')
        stream.seek(0)
        if space == LAB:
            require(role in ('measured_chart', 'synthetic') and name.suffix.lower() == '.json',
                    'Lab tables are only valid as measured chart or synthetic references')
            table = parse(stream.read())
            fields(table, 'role chart_id illuminant lab_d65_2')
            text(case.get('chart_id'), 'chart_id')
            require(table['role'] == role and table['illuminant'] == case['illuminant'] and
                    table['chart_id'] == label(case.get('chart_id')), 'chart ID, role or illuminant mismatch')
            values = table['lab_d65_2']
            require(isinstance(values, dict) and values.keys() == PATCHES.keys(), 'need p01..p24')
            for key, lab in values.items():
                require(isinstance(lab, list) and len(lab) == 3 and number(lab[0], 0, 100) and
                        all(number(c, -160, 160) for c in lab[1:]), f'invalid Lab: {key}')
                # Reject impossible negative X/Z before any patch is excluded by image QC.
                L, a, b = lab
                require(L/116 + a/500 >= 0 and L/116 - b/200 >= 0, f'negative XYZ: {key}')
            return values, dict(patches=len(values))
        require(role != 'measured_chart' and name.suffix.lower() in ('.tif', '.tiff'), 'expected TIFF')
        require(digest not in seen, f'reused image: {name}')
        seen.add(digest)
        try:
            return read_image(stream, asset, evidence)
        except (ValueError, RuntimeError, KeyError, OSError, struct.error, zlib.error) as exc:
            raise ValueError(f'{name}: {exc}') from exc


def regions(case, shape):
    if 'chart' in case:
        # Rectangle spans six by four full cell pitches, not the edge of the ink.
        x, y, w, h = coords(case['chart'], 4)
        require(0 <= x < x+w <= shape[1] and 0 <= y < y+h <= shape[0], 'chart out of bounds')
        boxes = []
        for i, (key, group) in enumerate(PATCHES.items()):
            row, col = divmod(i, 6)
            box = [x + (4*col+1)*w//24, y + (4*row+1)*h//16, w//12, h//8]
            boxes.append(dict(id=key, group=group, box=box))
    else:
        boxes = case['regions']
    require(isinstance(boxes, list) and 3 <= len(boxes) <= 256, 'need 3..256 regions')
    result = {}
    for item in boxes:
        fields(item, 'id group box')
        key = label(item['id'])
        require(key not in result and item['group'] in GROUPS, f'duplicate ROI or unknown group: {key}')
        x, y, w, h = coords(item['box'], 4)
        require(12 <= min(w, h) and max(w, h) <= 1024 and 0 <= x <= shape[1]-w and 0 <= y <= shape[0]-h,
                f'{key}: ROI too small, large or out of bounds')
        for _, (u, v, a, b) in result.values():
            require(x+w <= u or u+a <= x or y+h <= v or v+b <= y, f'overlapping ROI: {key}')
        result[key] = item['group'], item['box']
    return result


def linear(pixels, space):
    rgb = pixels.astype(np.float64)
    if pixels.dtype.kind == 'u':
        rgb /= np.iinfo(pixels.dtype).max
    if space == 'srgb':
        return np.where(rgb <= .04045, rgb / 12.92, ((rgb + .055) / 1.055) ** 2.4)
    require(space == 'linear-srgb', 'unsupported RGB transfer')
    return rgb


def to_lab(rgb):
    return xyz2lab(rgb @ RGB_TO_XYZ, illuminant='D65', observer='2')


def check_alignment(points, images, spaces, boxes):
    """Check existing alignment, never optimize a warp from measured colour errors."""
    require(isinstance(points, list) and 3 <= len(points) <= 16, 'need 3..16 textured checkpoints')
    height, width = images[0].shape[:2]
    checks = []
    for point in points:
        x, y = coords(point, 2)
        require(17 <= x < width-17 and 17 <= y < height-17, f'checkpoint outside margin: {point}')
        a, b = [to_lab(linear(im[y-17:y+18, x-17:x+18], s))[..., 0]
                for im, s in zip(images, spaces)]
        template = a[5:-5, 5:-5]
        require(template.std() >= 2 and b.std() >= 2, f'flat checkpoint: {point}')
        corr = match_template(b, template)
        j, i = np.unravel_index(corr.argmax(), corr.shape)
        peak = float(np.clip(corr[j, i], -1., 1.))
        dx, dy = int(i)-5, int(j)-5
        corr[max(0, int(j)-2):j+3, max(0, int(i)-2):i+3] = -1
        gap = peak - float(corr.max())
        require(peak >= LIMITS['min_correlation'] and gap >= LIMITS['min_peak_gap'] and
                math.hypot(dx, dy) <= LIMITS['max_shift_px'],
                f'unreliable alignment {point}: shift=({dx},{dy}), corr={peak:.3f}, gap={gap:.3f}')
        checks.append(dict(x=x, y=y, dx=dx, dy=dy, correlation=peak, peak_gap=gap))
    centers = np.array([(x+w/2, y+h/2) for _, (x, y, w, h) in boxes.values()])
    span = np.maximum(np.ptp(centers, axis=0), 25)
    scaled = (np.array(points) - np.mean(points, axis=0)) / span
    center = (centers.max(axis=0)+centers.min(axis=0))/2
    require(len(set(map(tuple, points))) == len(points) and
            np.all(np.min(points, axis=0) <= center) and np.all(np.max(points, axis=0) >= center) and
            np.linalg.svd(scaled, compute_uv=False)[-1] >= .25,
            'spread non-collinear checkpoints across the measured area')
    return checks


def measure(key, group, box, images, spaces, table):
    x, y, w, h = box
    row = dict(patch=key, group=group, x=x, y=y, w=w, h=h, pixels=w*h, status='ok')
    good = np.ones((h, w), dtype=bool)
    crops = {}
    for name, image, space in zip(('sample', 'reference'), images, spaces):
        rgb = linear(image[y:y+h, x:x+w], space)
        low, high = (rgb <= 0).any(axis=2), (rgb >= 1).any(axis=2)
        row[name+'_low'] = int(low.sum())
        row[name+'_high'] = int(high.sum())
        good &= ~(low | high)
        crops[name] = rgb
    row['joint_pixels'] = int(good.sum())
    if good.mean() < LIMITS['min_joint_fraction']:
        row['status'] = 'clipped'
        return row

    # Both estimates use the *same* surviving positions. One vote per patch, not per pixel.
    colors = {}
    for name, crop in crops.items():
        rgb = crop[good]
        center = np.median(rgb, axis=0)
        lab = to_lab(center)
        radius = float(np.percentile(np.linalg.norm(to_lab(rgb) - lab, axis=1), 95))
        row[name+'_radius95'] = radius
        # The radial gate alone can mistake an illumination gradient for grain.
        quadrants = [np.median(crop[i, j][good[i, j]], axis=0)
                     for i in (slice(None, h//2), slice(h//2, None))
                     for j in (slice(None, w//2), slice(w//2, None))]
        shift = float(np.linalg.norm(to_lab(np.array(quadrants))-lab, axis=1).max())
        row[name+'_quadrant_shift'] = shift
        if radius > LIMITS['max_lab_radius95'] or shift > LIMITS['max_quadrant_shift']:
            row['status'] = 'nonuniform'
        colors[name] = lab
        row[name+'_Y'] = float(center @ RGB_TO_XYZ[:, 1])
    if table is not None:
        colors['reference'] = np.array(table[key], dtype=float)
        lightness = float(colors['reference'][0])
        row['reference_Y'] = ((lightness+16)/116)**3 if lightness > 8 else lightness*(3/29)**3
    for name, lab in colors.items():
        for c, value in zip('Lab', lab):
            row[f'{name}_{c}'] = float(value)
        row[name+'_chroma'] = math.hypot(*lab[1:])
    if 'reference' in colors and row['status'] == 'ok':
        ref, sample = colors['reference'], colors['sample']
        row['de00'] = float(deltaE_ciede2000(ref, sample))
        for c, value in zip('Lab', sample-ref):
            row['delta_'+c] = float(value)
        row['delta_ab'] = math.hypot(*(sample-ref)[1:])
        if group == 'gray' and row['reference_Y'] > 0:
            row['gray_ev_gap'] = math.log2(row['sample_Y']) - math.log2(row['reference_Y'])
    return row


def quality(rows, chart, exposure):
    trusted = [r for r in rows if r['status'] == 'ok']
    rejected = ', '.join(f"{r['patch']}:{r['status']}" for r in rows if r['status'] != 'ok')
    require(len(trusted) >= max(3, LIMITS['min_patch_fraction']*len(rows)),
            f'insufficient patch coverage {len(trusted)}/{len(rows)}; {rejected}')
    if chart:
        gray = [r for r in trusted if r['group'] == 'gray']
        require(len(gray) >= 4, 'need at least four trusted gray patches')
        for name in (['sample', 'reference'] if exposure is not None else ['sample']):
            levels = [r[name+'_L'] for r in gray]
            require(np.all(np.diff(levels) < 0) and levels[0]-levels[-1] >= LIMITS['min_gray_span'],
                    f'{name}: expected descending gray row with L* span >= 20; check orientation/exposure')
    if exposure is None:
        return None
    fields(exposure, 'basis sample_ev reference_ev anchor')
    text(exposure['basis'], 'exposure basis')
    a, b = exposure['sample_ev'], exposure['reference_ev']
    require(number(a, -12, 12) and number(b, -12, 12) and abs(a-b) <= LIMITS['max_declared_ev_gap']+1e-9,
            'invalid EV or declared exposure mismatch')
    anchor = next((r for r in trusted if r['patch'] == exposure['anchor'] and r['group'] == 'gray'), None)
    require(anchor is not None, 'need a trusted gray exposure anchor')
    for side in ('sample', 'reference'):
        require(LIMITS['min_anchor_y'] <= anchor[side+'_Y'] <= LIMITS['max_anchor_y'] and
                anchor[side+'_chroma'] <= LIMITS['max_anchor_chroma'], f'{side}: anchor not neutral midtone')
    gap = anchor['gray_ev_gap']
    require(abs(gap) <= LIMITS['max_gray_ev_gap'], f'gray exposure mismatch: {gap:+.3f} EV (no correction)')
    return gap


def analyze_case(root, case, evidence, seen):
    sample_role, ref_role = ROLES[evidence]
    chart = 'chart' in case
    names = 'id illuminant setup sample ' + ('chart' if chart else 'regions')
    if ref_role:
        names += ' reference exposure'
        require(isinstance(case.get('reference'), dict), 'reference required')
        names += ' chart_id' if case['reference'].get('space') == LAB else ' checkpoints'
    fields(case, names)
    light = label(case['illuminant'])
    text(case['setup'], 'setup')
    if ref_role:
        text(light, 'illuminant')
        require(isinstance(case['exposure'], dict), 'exposure required')
    sample, info = load(root, case['sample'], sample_role, case, seen, evidence)
    require(isinstance(sample, np.ndarray), 'sample must be an image')
    boxes = regions(case, sample.shape)
    images = [sample]
    spaces = [case['sample']['space']]
    audit = dict(id=case['id'], sample=info)
    table = None
    if ref_role:
        ref, audit['reference'] = load(root, case['reference'], ref_role, case, seen, evidence)
        if isinstance(ref, dict):
            table = ref
        else:
            require(sample.shape == ref.shape, 'image size mismatch; pre-align, never resize here')
            require(evidence == 'synthetic' or not np.array_equal(sample, ref), 'identical image pixels')
            images.append(ref)
            spaces.append(case['reference']['space'])
            audit['alignment'] = check_alignment(case.get('checkpoints'), images, spaces, boxes)
    require(len(images) == 2 or chart, 'single image requires a 6x4 chart')
    rows = [dict(evidence=evidence, case=case['id'], illuminant=light,
                 **measure(key, group, box, images, spaces, table)) for key, (group, box) in boxes.items()]
    audit['anchor_ev_gap'] = quality(rows, chart, case.get('exposure'))
    return rows, audit


def summarize(rows):
    evidence = rows[0]['evidence']
    for scope in ('case', 'illuminant', 'overall'):
        keys = ['all'] if scope == 'overall' else sorted({r[scope] for r in rows})
        for key in keys:
            subset = [r for r in rows if scope == 'overall' or r[scope] == key]
            for group in ('all', *GROUPS):
                selected = [r for r in subset if group == 'all' or r['group'] == group]
                ok = [r for r in selected if r['status'] == 'ok']
                summary = dict(evidence=evidence, scope=scope, key=key, group=group,
                               cases=len({r['case'] for r in selected}), patches=len(selected), trusted=len(ok),
                               pixels=sum(r['pixels'] for r in selected),
                               joint_pixels=sum(r['joint_pixels'] for r in selected),
                               clipped=sum(r['status'] == 'clipped' for r in selected),
                               nonuniform=sum(r['status'] == 'nonuniform' for r in selected))
                for field in ('sample_low', 'sample_high', 'reference_low', 'reference_high'):
                    if selected and field in selected[0]:
                        summary[field+'_fraction'] = sum(r[field] for r in selected)/summary['pixels']
                if ok:
                    if group == 'gray':
                        summary['sample_chroma_mean'] = float(np.mean([r['sample_chroma'] for r in ok]))
                        gaps = [r['gray_ev_gap'] for r in ok if 'gray_ev_gap' in r]
                        if gaps:
                            summary['gray_ev_gap_median'] = float(np.median(gaps))
                    if evidence != 'capture_only':
                        de = [r['de00'] for r in ok]
                        summary.update(de00_mean=float(np.mean(de)), de00_median=float(np.median(de)),
                                       de00_p95=float(np.percentile(de, 95)), de00_max=max(de))
                        for field in ('delta_L', 'delta_a', 'delta_b', 'delta_ab'):
                            summary[field+'_mean'] = float(np.mean([r[field] for r in ok]))
                yield summary


def evaluate(path):
    raw = path.read_bytes()
    manifest = parse(raw)
    require(isinstance(manifest, dict), 'manifest object required')
    evidence = manifest.get('evidence')
    require(isinstance(evidence, str) and evidence in ROLES, 'unknown evidence class')
    fields(manifest, 'version evidence protocol cases' + (' film' if evidence == 'film_scan' else ''))
    require(type(manifest['version']) is int and manifest['version'] == 1, 'expected manifest version 1')
    text(manifest['protocol'], 'protocol')
    if evidence == 'film_scan':
        fields(manifest['film'], 'stock process paper scanner')
        for key, value in manifest['film'].items():
            text(value, key)
    cases = manifest['cases']
    require(isinstance(cases, list) and cases, 'no cases')
    seen, ids = set(), set()
    rows, audit = [], []
    reference_kind = None
    for case in cases:
        require(isinstance(case, dict), 'expected case object')
        require(('chart' in case) == ('chart' in cases[0]), 'do not pool chart and manual ROIs')
        key = label(case.get('id'))
        require(key not in ids, f'duplicate case: {key}')
        ids.add(key)
        try:
            patches, details = analyze_case(path.resolve().parent, case, evidence, seen)
        except (ValueError, OSError) as exc:
            raise ValueError(f'{key}: {exc}') from exc
        kind = 'none' if 'reference' not in case else ('table' if 'chart_id' in case else 'image')
        require(reference_kind in (None, kind), 'do not pool image and table comparisons')
        reference_kind = kind
        rows.extend(patches)
        audit.append(details)
    report = dict(evidence=evidence, reference_kind=reference_kind, measurement='CIELAB D65/2',
                  weighting='equal trusted patches', illuminants=sorted({r['illuminant'] for r in rows}),
                  manifest=manifest, manifest_sha256=hashlib.sha256(raw).hexdigest(),
                  tool_sha256=sha(Path(__file__)), limits=LIMITS, audit=audit,
                  versions=dict(python=platform.python_version(), numpy=np.__version__,
                                scipy=scipy.__version__, skimage=skimage.__version__, tifffile=tifffile.__version__),
                  summary=list(summarize(rows)))
    return report, rows


def write_csv(path, rows):
    keys = dict.fromkeys(key for row in rows for key in row)
    with path.open('x', encoding='utf-8', newline='') as f:
        writer = csv.DictWriter(f, fieldnames=list(keys))
        writer.writeheader()
        writer.writerows(rows)


def run(manifest, out):
    require(not out.exists(), f'output already exists: {out}')
    report, rows = evaluate(manifest)
    data = json.dumps(report, indent=2, ensure_ascii=False, allow_nan=False)
    out.mkdir(parents=True, exist_ok=False)
    write_csv(out/'patches.csv', rows)
    write_csv(out/'summary.csv', report['summary'])
    with (out/'report.json').open('x', encoding='utf-8') as f:
        f.write(data+'\n')
    print(f"{report['evidence']} | D65/2 | {out}")
    for row in rows:
        if row['status'] != 'ok':
            print(f"excluded {row['case']}/{row['patch']}: {row['status']}")
    for item in report['summary']:
        if item['scope'] == 'case' or item['group'] != 'all':
            continue
        score = (f"dE00 median={item['de00_median']:.4f}, p95={item['de00_p95']:.4f}"
                 if 'de00_median' in item else 'NO REFERENCE - measurements only')
        print(f"{item['scope']} {item['key']}: {item['trusted']}/{item['patches']} trusted; {score}")


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('manifest', type=Path)
    parser.add_argument('--out', type=Path, required=True, help='new directory; no overwrite')
    args = parser.parse_args()
    try:
        run(args.manifest, args.out)
    except (ValueError, OSError, RuntimeError) as error:
        sys.exit(f'calibration rejected: {error}')
