"""Offline photo point-response test. All decoded and rendered pixels stay in memory."""
import argparse
import csv
import hashlib
import io
import json
import subprocess
import sys
from datetime import datetime
from pathlib import Path

import numpy as np
import skimage
from skimage.color import deltaE_ciede2000, rgb2lab

ROOT = Path(__file__).resolve().parents[2]
RAW = ROOT.parent / 'raw-samples'
OUT = ROOT / 'build/photo-scene'
ENGINE = ROOT / 'engine/src/main/assets/engine/engine.bin'


def sha(path):
    with path.open('rb') as f:
        return hashlib.file_digest(f, 'sha256').hexdigest()


def catalogue():
    # Use the local name and checksum only. No URL access, absolute path or download.
    manifest = json.loads((RAW / '_catalog/manifest.json').read_text(encoding='utf-8-sig'))
    files = []
    for entry in sorted(manifest, key=lambda r: r['slug']):
        path = (RAW / entry['slug'] / Path(entry['file']).name).resolve()
        if not path.is_relative_to(RAW.resolve()) or sha(path) != entry['sha256']:
            raise ValueError(f"path / SHA mismatch: {entry['slug']}")
        files.append(path)
    if not files or len(set(files)) != len(files):
        raise ValueError('empty or duplicated manifest')
    return files


def write_csv(path, rows):
    with path.open('w', newline='', encoding='utf-8') as f:
        writer = csv.DictWriter(f, fieldnames=list(rows[0]))
        writer.writeheader()
        writer.writerows(rows)


def floats(stream, n):
    block = stream.read(n * 12)
    if len(block) != n * 12:
        raise ValueError('short native result')
    a = np.frombuffer(block, '<f4').reshape(n, 3)
    if not np.isfinite(a).all():
        raise ValueError('nonfinite native result')
    return a


def header(stream):
    return stream.readline().decode('ascii').strip().split()


def groups(x, names, n):
    y = x @ np.array([.2126, .7152, .0722])
    tone = np.digitize(y, [.01125, .045, .18, .72, 1.])
    labels = ['deep', 'shadow', 'lower-mid', 'upper-mid', 'highlight', 'white+']
    neg = x.min(axis=1) < 0
    high = x.max(axis=1) > 1
    yield 'all', 'all', slice(None)
    for i, label in enumerate(labels):
        if np.any(tone == i):
            yield 'all', label, tone == i
    for label, mask in [('any-negative', neg), ('any-over-one', high), ('unit-RGB', ~(neg | high))]:
        if mask.any():
            yield 'all', label, mask
    for i, name in enumerate(names):
        s = slice(i*n, (i+1)*n)
        yield name, 'all', s
        for j, label in enumerate(labels):
            idx = np.flatnonzero(tone[s] == j)
            if idx.size:
                yield name, label, idx + i*n


def metrics(ref, approx, sets, recipe, size):
    linear = approx[0].astype(float) - ref[0]
    delta = approx[1].astype(float) - ref[1]
    peak = abs(delta).max(axis=1)
    de = deltaE_ciede2000(rgb2lab(ref[1].astype(float)/255), rgb2lab(approx[1].astype(float)/255))
    if not np.isfinite(de).all():
        raise ValueError('invalid display difference')
    for name, region, s in sets:
        d, m, e = delta[s], peak[s], de[s]
        p95, p99 = np.percentile(m, [95, 99])
        r, g, b = d.mean(axis=0)
        yield dict(film=recipe[0], paper=recipe[1], route=recipe[2], size=size, scene=name,
                   region=region, n=m.size, mae=np.abs(d).mean(), rms=np.sqrt((d*d).mean()),
                   p95=p95, p99=p99, worst=m.max(), gt3_pct=100*(m>3).mean(), gt8_pct=100*(m>8).mean(),
                   bias_r=r, bias_g=g, bias_b=b, de00_mean=e.mean(), de00_p95=np.percentile(e, 95),
                   linear_rms=np.sqrt(np.square(linear[s]).mean()))


def compare(base, folder, rows, meta):
    if Path(base).name != base or base in ('..', '.'):
        raise ValueError('use the run folder name only')
    old = OUT / base
    prior = json.loads((old/'run.json').read_text(encoding='utf8'))
    if prior['inputs'] != meta['inputs'] or prior['engine_sha256'] != meta['engine_sha256']:
        raise ValueError('cannot compare: changed material asset, samples or white mode')
    if 'reference_sha256' in prior and prior['reference_sha256'] != meta['reference_sha256']:
        raise ValueError('exact response changed; inspect separately instead of attributing to preview')
    keys = ('film', 'paper', 'route', 'size', 'scene', 'region', 'n')
    def keyed(data):
        return {tuple(str(r[k]) for k in keys): r for r in data}
    with (old/'metrics.csv').open(newline='') as f:
        before = keyed(csv.DictReader(f))
    after = keyed(rows)
    if before.keys() != after.keys():
        raise ValueError('cannot compare: different coverage')
    diffs = []
    for key, row in after.items():
        diff = {k: row[k] for k in keys}
        for k in ('rms', 'p99', 'worst', 'de00_p95', 'linear_rms'):
            diff[k] = row[k] - float(before[key][k])
        diffs.append(diff)
    write_csv(folder/'changes.csv', diffs)
    # A strict no-regression signal on whole scenes; not a visual acceptability limit.
    worse = [d for d in diffs if d['region']=='all' and (d['rms'] > 1e-5 or d['p99'] > 1e-5)]
    print(f'Comparison vs {base}: {len(worse)} increased RMS or p99 rows')
    return 1 if worse else 0


def main():
    ap = argparse.ArgumentParser(description=__doc__)
    ap.add_argument('--expanded', action='store_true')
    ap.add_argument('--compare', help='prior run directory name in build/photo-scene')
    args = ap.parse_args()
    mode = 'expanded' if args.expanded else 'original'
    files = catalogue()
    exe = OUT / 'photo_scene.exe'
    folder = OUT / datetime.now().strftime(mode+'-%Y%m%d-%H%M%S-%f')
    folder.mkdir()
    print(f'{folder} | {len(files)} RAW files SHA-verified, {mode} white')
    # The project TIFF probe can warn even on files decoded successfully as RAW.
    with (folder/'decoder.log').open('wb') as log:
        native = subprocess.run([exe, ENGINE, mode, *files], stdout=subprocess.PIPE, stderr=log)
    if native.returncode:
        raise RuntimeError(f"native error {native.returncode}; inspect {folder/'decoder.log'}")
    stream = io.BytesIO(native.stdout)
    names, data, scenes = [], [], []
    failed = False
    for i, path in enumerate(files):
        tag, index, decoder, *shape = header(stream)
        if int(index) != i or tag not in ('SCENE', 'SKIP'):
            raise ValueError('bad scene header')
        name = path.parent.name
        record = dict(scene=name, decoder=decoder, width=0, height=0, n=0, samples_sha256='')
        scenes.append(record)
        if tag == 'SKIP':
            print('EXCLUDED', name, decoder)
            failed |= decoder == 'decode-error'
            continue
        w, h, n = map(int, shape)
        if n != 128**2:
            raise ValueError('unexpected sampling budget')
        x = floats(stream, n)
        data.append(x)
        names.append(name)
        record.update(width=w, height=h, n=n, samples_sha256=hashlib.sha256(x).hexdigest())
        print(f'{name:30} {decoder:8} {w}x{h}  min={x.min():.5f} max={x.max():.5f}  neg={(x.min(1)<0).mean():.2%} over={(x.max(1)>1).mean():.2%}')
    x = np.concatenate(data)
    sets = list(groups(x, names, 128**2))
    meta = dict(inputs=dict(white=mode, scenes=scenes), engine_sha256=sha(ENGINE), exe_sha256=sha(exe),
                python=sys.version, numpy=np.__version__, skimage=skimage.__version__)
    rows, peaks, fingerprints = [], [], {}
    print(f'{len(names)} sensor scenes, {len(x)} points per stock. RMS / p95 / p99 / max (codes), p95 DE00')
    while (line := header(stream)) != ['DONE']:
        if len(line) != 4 or line[0] != 'STOCK':
            raise ValueError('bad stock header')
        ref = floats(stream,len(x)), floats(stream,len(x))
        fingerprints[line[1]] = hashlib.sha256(ref[0]).hexdigest()
        for size in (33,65):
            if header(stream) != ['CUBE',str(size)]:
                raise ValueError('bad cube header')
            approx = floats(stream,len(x)), floats(stream,len(x))
            batch = list(metrics(ref, approx, sets, line[1:], size))
            rows.extend(batch)
            d = approx[1] - ref[1]
            i, c = np.unravel_index(np.abs(d).argmax(), d.shape)
            peaks.append(dict(film=line[1], size=size, scene=names[i//(128**2)],
                              point=i%(128**2), channel='RGB'[c], signed_codes=d[i,c],
                              y_linear=x[i] @ [.2126,.7152,.0722],
                              min_linear=x[i].min(), max_linear=x[i].max()))
            a = batch[0]
            print(f"{line[1]:24} {size}  {a['rms']:6.3f} {a['p95']:6.3f} {a['p99']:6.3f} {a['worst']:7.3f}  {a['de00_p95']:6.3f}")
    if stream.read() or len(rows) != len(sets)*8*2:
        raise ValueError('incomplete or unexpected case set')
    meta['reference_sha256'] = fingerprints
    write_csv(folder/'peaks.csv', peaks)
    write_csv(folder/'scenes.csv', scenes)
    write_csv(folder/'metrics.csv', rows)
    write_csv(folder/'stocks.csv', [r for r in rows if r['scene']==r['region']=='all'])
    (folder/'run.json').write_text(json.dumps(meta, indent=2), encoding='utf8')
    pooled = []
    for size in (33,65):
        for region in dict.fromkeys(r['region'] for r in rows if r['scene']=='all'):
            part = [r for r in rows if r['size']==size and r['scene']=='all' and r['region']==region]
            values = {k: np.mean([a[k] for a in part]) for k in
                      ('mae','gt3_pct','gt8_pct','bias_r','bias_g','bias_b','de00_mean')}
            for k in ('rms','linear_rms'):
                values[k] = np.sqrt(np.mean([a[k]**2 for a in part]))
            pooled.append(dict(size=size, region=region, points_per_stock=part[0]['n'], **values))
        totals = [r for r in rows if r['size']==size and r['scene']==r['region']=='all']
        print(f"{size} pooled RMS {np.sqrt(np.mean([a['rms']**2 for a in totals])):.4f}  >3 codes {np.mean([a['gt3_pct'] for a in totals]):.3f}%  >8 codes {np.mean([a['gt8_pct'] for a in totals]):.3f}%")
        for level in ('all', 'tone'):
            parts = [r for r in rows if r['size']==size and r['scene']!='all' and (r['region']=='all')==(level=='all') and r['n']>=256]
            for r in sorted(parts, key=lambda r:-r['rms'])[:4]:
                print(f"  {r['film']} {r['scene']} {r['region']} n={r['n']} RMS={r['rms']:.3f} p99={r['p99']:.3f} max={r['worst']:.3f}")
    write_csv(folder/'pooled.csv', pooled)
    status = compare(args.compare,folder,rows,meta) if args.compare else 0
    return 2 if failed else status


if __name__ == '__main__':
    sys.exit(main())
