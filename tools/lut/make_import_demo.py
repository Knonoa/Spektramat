"""Build a ZIP of five original sRGB LUTs for the Android import flow (requires Pillow).

    python tools/lut/make_import_demo.py [output.zip]
"""

import argparse
from io import BytesIO
from pathlib import Path
from zipfile import ZIP_DEFLATED, ZipFile, ZipInfo

from PIL import Image

HERE = Path(__file__).resolve().parent
DEFAULT = HERE.parents[1] / 'build' / 'external-luts' / 'demo' / 'Spektramat-5-Looks.zip'

HONEY = b'''LUT_1D_SIZE 4
0.035 0.02 0.04
0.33 0.30 0.26
0.76 0.69 0.61
1 .971 .90
'''

FROST = b'''LUT_1D_SIZE 3
LUT_3D_SIZE 2
0.02 0.02 0.02
.52 .51 .55
.98 .98 .98
0.04 0.065 0.11
.89 .17 .21
.10 .92 .12
.90 .92 .13
.02 .12 .95
.95 .08 .94
.09 .92 .91
.95 .98 1
'''


def silver():
    # Headerless 3DL: blue changes fastest. Both ranges reach 255.
    rows = ['0 85 170 255']
    for r in range(4):
        for g in range(4):
            for b in range(4):
                y = round(85 * (.26 * r + .64 * g + .10 * b))
                rows.append(f'{y} {y} {y}')
    return ('\n'.join(rows) + '\n').encode('ascii')


def lilac():
    # Level 4 Hald: 16**3 colours laid out in a 64x64 image, red fastest.
    image = Image.new('RGB', (64, 64))
    image.putdata([
        (round(255 * (.04 + .94 * r / 15)),
         round(255 * (.02 + .87 * g / 15 + .09 * b / 15)),
         round(255 * (.08 + .84 * b / 15)))
        for b in range(16) for g in range(16) for r in range(16)
    ])
    data = BytesIO()
    image.save(data, format='PNG')
    return data.getvalue()


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('output', nargs='?', type=Path, default=DEFAULT)
    output = parser.parse_args().output
    if output.suffix.lower() != '.zip':
        parser.error('Expected an output file ending in .zip')
    files = {
        'Color/Amber Slate.cube': (HERE / 'Amber-Slate.cube').read_text(encoding='utf-8'),
        'Color/Honey.CUBE': HONEY,
        'Color/Frost.cube': FROST,
        'Mono/Silver.3dl': silver(),
        'Hald/Lilac.png': lilac(),
    }
    output.parent.mkdir(parents=True, exist_ok=True)
    with ZipFile(output, 'w') as archive:
        for name, data in files.items():
            archive.writestr(ZipInfo(name), data, compress_type=ZIP_DEFLATED)
    print(output)


if __name__ == '__main__':
    main()
