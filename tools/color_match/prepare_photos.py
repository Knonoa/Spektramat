"""Prepare the nine CC0 validation scenes from local RAWs. Does not download data."""
import argparse
import hashlib
from pathlib import Path

from PIL import Image
import rawpy

# raw.pixls.us sample number, local sample name, SHA-256 of the original bytes.
# Keep the names stable: benchmark.py picks other references in sorted cyclic order.
PHOTOS = (
    (6936, 'sony-a7m4-arw.arw',
     '639a6d4db881f1359e3ea7e1137b314e59417d24e6d4d862b7202111a2c823b2'),
    (4664, 'canon-r-cr3.cr3',
     '90bbf397b592f9ce9799477df4affbdf0025578c07eac26f928696b0d40d5121'),
    (1517, 'panasonic-gh5-rw2.rw2',
     'dae2281df393d8c3c1b8c513d00985f1834ae0e69ce18fbd571370c25d95d22b'),
    (6168, 'google-pixel7pro-dng.dng',
     '6b921558944db5fdb4f1c63dc64919b6666ef700857a187e18500099c6e7c6c6'),
    (3372, 'apple-iphonexs-dng.dng',
     '50bc64ee8cfbbfb6c0531e29ab428ff985506a16fe2d1d2e74656f21b54505f6'),
    (4264, 'apple-iphone12pro-dng.dng',
     'e91e77a4533ed7cce551d83330676ea5c47dd5e55fb38adda7819366afdbdfc2'),
    (3662, 'xiaomi-mi8-dng.dng',
     'f1793dd915e12a7c7c0a8a83cab269f05ae99cc6155e81dc913feed57e6ce8a5'),
    (3228, 'xiaomi-redminote7-dng.dng',
     '0fb715f9427037cb72f13f27f51e2f0bfe825a9ed06a4ef743800d095781ff04'),
    (1603, 'leica-m10-dng-uncompressed.dng',
     '26be5e06dfb53a2938dab3ca8f06024533a9c0dd0c652938f39eb48bc325f95e'),
)


def prepare(root: Path, out: Path) -> None:
    if out.exists():
        raise FileExistsError(out)
    files = []
    for number, name, expected in PHOTOS:
        path = root / Path(name).stem / name
        with path.open('rb') as src:
            digest = hashlib.file_digest(src, 'sha256').hexdigest()
        if digest != expected:
            raise ValueError(f'raw.pixls.us #{number}: SHA-256 mismatch for {path}')
        files.append(path)
    out.mkdir(parents=True)
    for path in files:
        with rawpy.imread(str(path)) as raw:
            rgb = raw.postprocess(use_camera_wb=True, half_size=True, output_color=rawpy.ColorSpace.sRGB,
                                  gamma=(2.4, 12.92), output_bps=8)
        photo = Image.fromarray(rgb)
        photo.thumbnail((960, 960), Image.Resampling.LANCZOS)
        target = out / (path.stem + '.png')
        photo.save(target)
        print(target, photo.size)


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--raw', required=True, type=Path, help='Local root with <stem>/<filename> sample folders')
    parser.add_argument('--out', required=True, type=Path, help='New output directory')
    args = parser.parse_args()
    prepare(args.raw, args.out)
