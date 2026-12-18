"""Run real third-party files through the Android review, LUT cache and print paths."""
import argparse
from base64 import b64encode
import hashlib
import json
from pathlib import Path
import re
import subprocess

APP = 'com.spektra.latent.test'
ROOT = 'files/downloaded-luts'
ERRORS = {'orphan_1d_input_range': 'Shaper', 'over_16_mib_and_grid_65': 'TooLarge'}


def run(args):
    def adb(*cmd, data=None):
        return subprocess.run([args.adb, '-s', args.serial, *cmd], input=data, stdout=subprocess.PIPE, check=True).stdout

    if adb('shell', 'getprop', 'ro.kernel.qemu').strip() != b'1':
        raise RuntimeError('Use a disposable emulator with the core instrumentation APK installed')
    samples = json.loads(Path(__file__).with_name('manifest.json').read_text('utf-8'))
    cases = []
    staged = {}
    for row in samples:
        name = row['filename']
        if not re.fullmatch(r'[A-Za-z0-9][A-Za-z0-9_.-]+', name) or name in staged:
            raise ValueError(name)
        path = args.downloads / name
        if path.stat().st_size != row['bytes'] or hashlib.sha256(path.read_bytes()).hexdigest() != row['sha256']:
            raise ValueError(f'Expected original bytes: {path}')
        staged[name] = path
        cases.append(f"{name}\t{ERRORS[row['reject_reason']] if row['reject'] else row['expected_grid']}\n")
    args.out.mkdir(parents=True, exist_ok=False)
    adb('shell', 'run-as', APP, 'mkdir', '-p', ROOT)
    staged['source.png'] = args.source
    staged['cases.tsv'] = ''.join(cases).encode('utf8')
    outputs = [name + '.png' for name in staged if name.startswith(('slay-', 'mmode-'))]
    try:
        for name, content in staged.items():
            raw = content.read_bytes() if isinstance(content, Path) else content
            dest = f'{ROOT}/{name}'
            # adb on Windows can translate binary stdin. Verify on the emulator, even for the 80 MB rejection sample.
            adb('shell', '-T', f"run-as {APP} sh -c 'base64 -d > {dest}'", data=b64encode(raw))
            digest = adb('shell', 'run-as', APP, 'sha256sum', dest).split()[0].decode()
            if digest != hashlib.sha256(raw).hexdigest():
                raise RuntimeError(f'Transfer corrupted: {name}')
        print(f'{len(samples)} files verified on Android', flush=True)
        log = adb('shell', 'am', 'instrument', '-w', '-r', '-e', 'class',
                  'com.spektra.latent.engine.CubeDraftTest', f'{APP}/androidx.test.runner.AndroidJUnitRunner').decode()
        (args.out / 'instrumentation.log').write_text(log, encoding='utf-8')
        if 'OK (2 tests)' not in log or log.count('INSTRUMENTATION_STATUS_CODE: 0') != 2:
            raise RuntimeError(log)
        for name in outputs:
            raw = adb('exec-out', 'run-as', APP, 'cat', f'{ROOT}/{name}')
            if not raw.startswith(b'\x89PNG\r\n\x1a\n'):
                raise RuntimeError(f'Missing proof for {name}')
            (args.out / name).write_bytes(raw)
        print('Preview and saved prints matched. All expected failures rejected without registration.')
    finally:
        adb('shell', 'run-as', APP, 'rm', '-f', *(f'{ROOT}/{p}' for p in [*staged, *outputs]))


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--adb', default='adb')
    parser.add_argument('--serial', required=True)
    parser.add_argument('--source', required=True, type=Path, help='An ordinary SDR sRGB photograph as PNG')
    parser.add_argument('--downloads', required=True, type=Path)
    parser.add_argument('--out', required=True, type=Path)
    run(parser.parse_args())
