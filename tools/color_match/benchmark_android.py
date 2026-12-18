"""Run the 9x5 optional Android cross-scene test on a disposable emulator with the core test APK installed."""
import argparse
from base64 import b64encode
import csv
from io import StringIO
from pathlib import Path
import re
import statistics
import subprocess
import uuid

APP = 'com.spektra.latent.test'
TEST = 'com.spektra.latent.engine.ReferenceMatchTest#crossSceneHoldout'
STYLES = ('amber', 'blue', 'cross', 'faded', 'bleach')


def run(args):
    if args.out.exists():
        raise FileExistsError(args.out)
    photos = sorted(args.photos.glob('*.png'))
    if len(photos) != 9 or any(not re.fullmatch(r'[a-z0-9-]+', f.stem) for f in photos):
        raise ValueError('Expected the 9 PNGs produced by prepare_photos.py')
    targets = {f'{style}-{f.name}': args.graded / f'{style}-{f.name}' for style in STYLES for f in photos}
    if not all(path.is_file() for path in targets.values()):
        raise FileNotFoundError('Expected all 45 graded images produced by benchmark.py')
    proofs = list(dict.fromkeys(args.proof))
    if any(f'{key}.png' not in targets for key in proofs):
        raise ValueError('Use a case ID from the comparison set, e.g. blue-xiaomi-mi8-dng')
    proof_dir = args.out.with_suffix('.prints')
    if proofs and proof_dir.exists():
        raise FileExistsError(proof_dir)
    labels = ['lite', 'ai'] if args.ai else ['lite']
    exports = [f'{label}-{key}.png' for key in proofs for label in labels]
    files = {f'sources/{f.name}': f for f in photos} | targets

    def adb(*cmd, data=None):
        return subprocess.run([args.adb, '-s', args.serial, *cmd], input=data, stdout=subprocess.PIPE, check=True).stdout

    if adb('shell', 'getprop', 'ro.kernel.qemu').strip() != b'1':
        raise RuntimeError('Use a disposable emulator: the test registers LUTs in the core test package.')
    folder = 'match-' + uuid.uuid4().hex
    remote = f'cache/{folder}'
    adb('shell', 'run-as', APP, 'mkdir', '-p', f'{remote}/sources')
    try:
        for name, photo in files.items():
            # Keep the transfer binary-safe even with Windows adb stdin in text mode.
            dest = f'{remote}/{name}'
            raw = photo.read_bytes()
            adb('shell', '-T', f"run-as {APP} sh -c 'base64 -d > {dest}'", data=b64encode(raw))
            if adb('exec-out', 'run-as', APP, 'cat', dest) != raw:
                raise RuntimeError(f'Fixture verification failed: {name}')
        print('Verified all 54 inputs. Running Android fits and saved-LUT prints...', flush=True)
        log = adb('shell', 'am', 'instrument', '-w', '-r', '-e', 'class', TEST,
                  '-e', 'matchHoldout', folder, '-e', 'matchAI', 'yes' if args.ai else 'no',
                  *(['-e', 'matchProofs', ','.join(proofs)] if proofs else []),
                  f'{APP}/androidx.test.runner.AndroidJUnitRunner').decode()
        if 'INSTRUMENTATION_STATUS_CODE: 0' not in log or 'OK (1 test)' not in log:
            raise RuntimeError(log)
        result = adb('exec-out', 'run-as', APP, 'cat', f'{remote}/results.csv').decode('utf-8')
        rows = list(csv.DictReader(StringIO(result)))
        metrics = ['unedited', 'android60', 'auto', 'protected', 'default'] + (['ai'] if args.ai else [])
        if (len(rows) != 45 or {f"{r['look']}-{r['scene']}.png" for r in rows} != set(targets)
                or any(not 0 <= float(r[key]) <= 255 for r in rows for key in metrics)
                or any(not 0 <= float(r[key]) <= 100 for r in rows for key in (['strength', 'aiStrength'] if args.ai else ['strength']))):
            raise ValueError('Android output is incomplete or invalid')
        args.out.parent.mkdir(parents=True, exist_ok=True)
        if exports:
            proof_dir.mkdir()
            for name in exports:
                data = adb('exec-out', 'run-as', APP, 'cat', f'{remote}/{name}')
                if not data.startswith(b'\x89PNG\r\n\x1a\n'):
                    raise RuntimeError(f'Missing comparison print: {name}')
                (proof_dir / name).write_bytes(data)
        with args.out.open('x', encoding='utf-8', newline='') as out:
            out.write(result)
        for key in metrics:
            print(key, statistics.mean(float(r[key]) for r in rows), 'wins',
                  sum(float(r[key]) < float(r['unedited']) for r in rows))
        print('Fitted:', sum(r['fitted'] == 'true' for r in rows), 'of', len(rows))
    finally:
        # Only remove the explicit files staged under this run's private random cache directory.
        adb('shell', 'run-as', APP, 'rm', '-f', *(f'{remote}/{p}' for p in [*files, *exports, 'results.csv']))
        adb('shell', 'run-as', APP, 'rmdir', f'{remote}/sources', remote)


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--ai', action='store_true', help='Also run the optional CanonCGT backend; requires -PcanonMatch=true')
    parser.add_argument('--proof', action='append', default=[], metavar='STYLE-SCENE',
                        help='Save an Android PNG per mode for this case beside the CSV (.prints/); repeatable')
    parser.add_argument('--adb', default='adb')
    parser.add_argument('--serial', required=True, help='Disposable emulator serial')
    parser.add_argument('--photos', required=True, type=Path, help='The same fresh nine PNGs passed to benchmark.py')
    parser.add_argument('--graded', required=True, type=Path, help='Output directory of the desktop benchmark')
    parser.add_argument('--out', required=True, type=Path, help='New CSV file')
    run(parser.parse_args())
