"""Deterministic synthetic depth fixtures; Python standard library only.

Run from any directory. Packed DNGs really declare/store 10 or 14 bits per
sample, rather than only changing WhiteLevel in a sixteen-bit container.
"""
from pathlib import Path
import struct
import zlib

DEST = Path(__file__).resolve().parents[2] / 'core/src/androidTest/assets/bit-depth'
WIDTH, HEIGHT = 256, 64


def levels(bits):
    maximum = (1 << bits) - 1
    black, white = maximum // 32, maximum - maximum // 16
    middle = (black + white) // 2
    return [0, black - 1, black, middle, middle + 1, white - 1, white, maximum]


def png(bits):
    def chunk(kind, data):
        return struct.pack('>I', len(data)) + kind + data + struct.pack('>I', zlib.crc32(kind + data))
    row = b'\0' + b''.join((bytes([v]) if bits == 8 else struct.pack('>H', v)) * 3
                           for v in levels(bits) for _ in range(WIDTH // 8))
    data = b'\x89PNG\r\n\x1a\n' + chunk(b'IHDR', struct.pack('>IIBBBBB', WIDTH, HEIGHT, bits, 2, 0, 0, 0))
    data += chunk(b'sRGB', b'\0') + chunk(b'IDAT', zlib.compress(row * HEIGHT)) + chunk(b'IEND', b'')
    (DEST / f'rgb{bits}.png').write_bytes(data)


def dng(bits):
    values = [v for v in levels(bits) for _ in range(WIDTH // 8)]
    if bits == 16:
        row = struct.pack('<' + 'H' * WIDTH, *values)
    else:
        # TIFF FillOrder=1: most significant sample bit first, row byte-aligned.
        row = int(''.join(f'{v:0{bits}b}' for v in values), 2).to_bytes(WIDTH * bits // 8, 'big')
    pixels = row * HEIGHT
    short = lambda *vs: struct.pack('<' + 'H' * len(vs), *vs)
    long = lambda *vs: struct.pack('<' + 'I' * len(vs), *vs)
    maximum = (1 << bits) - 1
    matrix = b''.join(long(int(r == c), 1) for r in range(3) for c in range(3))
    tags = [
        (256, 3, 1, short(WIDTH)), (257, 3, 1, short(HEIGHT)),
        (258, 3, 1, short(bits)), (259, 3, 1, short(1)), (262, 3, 1, short(32803)),
        (266, 3, 1, short(1)), (273, 4, 1, long(0)), (277, 3, 1, short(1)),
        (278, 3, 1, short(HEIGHT)), (279, 4, 1, long(len(pixels))),
        (33421, 3, 2, short(2, 2)), (33422, 1, 4, bytes([0, 1, 1, 2])),
        (50706, 1, 4, bytes([1, 4, 0, 0])), (50714, 3, 1, short(maximum // 32)),
        (50717, 3, 1, short(maximum - maximum // 16)), (50721, 5, 9, matrix),
        (50728, 5, 3, long(1, 1) * 3),
    ]
    start = 8 + 2 + 12 * len(tags) + 4
    output, extra = bytearray(b'II*\0\x08\0\0\0' + short(len(tags))), bytearray()
    for tag, kind, count, data in tags:
        if tag == 273:
            data = long(start)
        output += short(tag, kind) + long(count)
        if len(data) <= 4:
            output += data.ljust(4, b'\0')
        else:
            output += long(start + len(pixels) + len(extra))
            extra += data
    output += long(0) + pixels + extra
    (DEST / f'bayer{bits}.dng').write_bytes(output)


if __name__ == '__main__':
    DEST.mkdir(parents=True, exist_ok=True)
    for depth in (8, 16):
        png(depth)
    for depth in (10, 14, 16):
        dng(depth)
    print(DEST)
