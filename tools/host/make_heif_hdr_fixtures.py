"""Reproducible synthetic HDR patches. Requires numpy, pillow-heif, and FFmpeg/libaom.

python make_heif_hdr_fixtures.py --ffmpeg /path/to/ffmpeg
No camera photographs or third-party test pictures are redistributed.
"""
import argparse
import struct
import subprocess
import zlib
from pathlib import Path

import numpy as np
import pillow_heif

ROOT = Path(__file__).resolve().parents[2]
OUT = ROOT / 'core/src/androidTest/assets/hdr-formats'


def box(kind, payload):
    return struct.pack('>I4s', len(payload) + 8, kind) + payload


def boxes(data):
    pos = 0
    while pos < len(data):
        size, kind = struct.unpack_from('>I4s', data, pos)
        assert size >= 8 and pos + size <= len(data)
        yield kind, data[pos + 8:pos + size]
        pos += size


def heic_parts(data):
    top = dict(boxes(data))
    meta = dict(boxes(top[b'meta'][4:]))
    props = dict(boxes(meta[b'iprp']))
    return top[b'mdat'], props[b'ipco'], props[b'ipma'][11:]


def gain_heic(base, gain, apple, avif=False, exif=False):
    # Each input contains a single hvc1 item. Repackage without reencoding pixels.
    bp, bc, ba = heic_parts(base)
    gp, gc, ga = heic_parts(gain)
    nb = len(list(boxes(bc)))
    ng = len(list(boxes(gc)))
    ga = bytes([(v & 128) | ((v & 127) + nb) for v in ga])
    extra = b''
    items = [(1, b'hvc1', bp), (2, b'hvc1', gp)]
    if apple:
        aux = box(b'auxC', b'\0' * 4 + b'urn:com:apple:photo:2020:aux:hdrgainmap\0')
        gc += aux
        ga += bytes([nb + ng + 1])
        # Headroom ratio 4, metadata attached to base through cdsc.
        xmp = (b'<x:xmpmeta xmlns:x="adobe:ns:meta/"><rdf:RDF '
               b'xmlns:rdf="http://www.w3.org/1999/02/22-rdf-syntax-ns#">'
               b'<rdf:Description xmlns:HDRGainMap="http://ns.apple.com/HDRGainMap/1.0/" '
               b'HDRGainMap:HDRGainMapVersion="65536" HDRGainMap:HDRGainMapHeadroom="4"/>'
               b'</rdf:RDF></x:xmpmeta>')
        if exif:
            # Apple Maker33=1 / Maker48=0 -> 3 stops -> 8x headroom.
            maker = b'Apple iOS\0\0\1MM' + struct.pack('>H', 2)
            maker += struct.pack('>HHII', 33, 10, 1, 42) + struct.pack('>HHII', 48, 10, 1, 50)
            maker += b'\0'*2 + struct.pack('>ii', 1, 1) + struct.pack('>ii', 0, 1)
            tiff = b'MM\0*' + struct.pack('>I', 8)
            tiff += struct.pack('>HHHII', 1, 0x8769, 4, 1, 26) + b'\0'*4
            tiff += struct.pack('>HHHII', 1, 0x927c, 7, len(maker), 44) + b'\0'*4 + maker
            items += [(3, b'Exif', b'\0'*4 + tiff)]
        else:
            items += [(3, b'mime', xmp)]
        refs = box(b'auxl', struct.pack('>HHH', 2, 1, 1)) + box(b'cdsc', struct.pack('>HHH', 3, 1, 1))
    else:
        # ISO 21496-1 mono gain: boost = 2 ** (2 * G), base/alt offsets = 0.
        frac = lambda n: struct.pack('>iI', n, 1)
        metadata = b'\0' * 5 + b'\x40' + frac(0) + frac(2)
        metadata += frac(0) + frac(2) + frac(1) + frac(0) + frac(0)
        items += [(3, b'tmap', metadata)]
        refs = box(b'dimg', struct.pack('>HHHH', 3, 2, 1, 2))
    infe = b''
    for ident, kind, _ in items:
        payload = b'\x02\0\0\0' + struct.pack('>HH', ident, 0) + kind + b'\0'
        if kind == b'mime':
            payload += b'application/rdf+xml\0\0'
        infe += box(b'infe', payload)
    ipma = b'\0' * 4 + struct.pack('>I', 2)
    ipma += struct.pack('>HB', 1, len(ba)) + ba + struct.pack('>HB', 2, len(ga)) + ga
    if avif:
        # The alternative rendition has the base dimensions and primaries.
        ipma = ipma[:4] + struct.pack('>I', 3) + ipma[8:]
        props = list(boxes(bc))
        assoc = bytes(i + 1 for i, (kind, _) in enumerate(props) if kind in (b'ispe', b'pixi', b'colr'))
        ipma += struct.pack('>HB', 3, len(assoc)) + assoc
    iprp = box(b'iprp', box(b'ipco', bc + gc) + box(b'ipma', ipma))
    ftyp = box(b'ftyp', b'avif\0\0\0\0avifmif1miaftmap' if avif else b'heix\0\0\0\0mif1heixmiaf')
    grpl = box(b'grpl', box(b'altr', b'\0'*4 + struct.pack('>IIII', 1, 2, 3, 1))) if avif else b''

    def meta(start):
        iloc = b'\0' * 4 + b'\x44\x40' + struct.pack('>H', len(items))
        pos = start
        for ident, _, payload in items:
            iloc += struct.pack('>HHIHII', ident, 0, pos, 1, 0, len(payload))
            pos += len(payload)
        return box(b'meta', b'\0' * 4 + box(b'hdlr', b'\0' * 8 + b'pict' + b'\0' * 13)
                   + box(b'iloc', iloc) + box(b'iinf', b'\0' * 4 + struct.pack('>H', len(items)) + infe)
                   + box(b'pitm', b'\0' * 4 + struct.pack('>H', 1)) + iprp + box(b'iref', b'\0' * 4 + refs) + grpl)
    m = meta(0)
    m = meta(len(ftyp) + len(m) + 8)
    return ftyp + m + box(b'mdat', b''.join(p for _, _, p in items))


def png_chunk(kind, data):
    return struct.pack('>I', len(data)) + kind + data + struct.pack('>I', zlib.crc32(kind + data))


def main():
    args = argparse.ArgumentParser()
    args.add_argument('--ffmpeg', required=True)
    ff = args.parse_args().ffmpeg
    OUT.mkdir(parents=True, exist_ok=True)
    for depth in (10, 12):
        maxv = (1 << depth) - 1
        values = [0, maxv // 8 + 1, maxv // 4 + 1, (maxv + 1) // 2,
                  (maxv + 1) // 2 + 1, 3 * (maxv + 1) // 4, 7 * (maxv + 1) // 8, maxv]
        y = np.tile(np.repeat(values, 32), (64, 1)).astype('<u2')
        uv = np.full_like(y, (maxv + 1) // 2)
        raw = y.tobytes() + uv.tobytes() * 2
        rgb = np.repeat((y << (16 - depth))[:, :, None], 3, axis=2)
        for name, prim, trc in [('sdr', 1, 13), ('pq', 9, 16), ('hlg', 9, 18)]:
            im = pillow_heif.from_bytes('RGB;16', (256, 64), rgb.tobytes())
            im.save(OUT / f'{depth}bit-{name}.heic', quality=-1, chroma='444',
                    color_primaries=prim, transfer_characteristics=trc,
                    matrix_coefficients=9 if prim == 9 else 1, save_nclx_profile=True, bit_depth=depth)
            cmd = [ff, '-v', 'error', '-y', '-f', 'rawvideo', '-pixel_format', f'yuv444p{depth}le',
                   '-video_size', '256x64', '-color_range', 'pc', '-i', 'pipe:0',
                   '-frames:v', '1', '-c:v', 'libaom-av1', '-crf', '0', '-cpu-used', '8',
                   '-color_range', 'pc', '-color_primaries', str(prim), '-color_trc', str(trc),
                   '-colorspace', '9' if prim == 9 else '1', str(OUT / f'{depth}bit-{name}.avif')]
            subprocess.run(cmd, input=raw, check=True)
            # FFmpeg 7.1 can omit primaries/trc from nclx unless also attached to input.
            path = OUT / f'{depth}bit-{name}.avif'
            data = bytearray(path.read_bytes())
            off = data.index(b'nclx') + 4
            data[off:off + 4] = struct.pack('>HH', prim, trc)
            path.write_bytes(data)
    # cICP HDR PNG carries the original 16bit codes, including adjacent values.
    values = [0, 8192, 16384, 32768, 32769, 49152, 57344, 65535]
    y = np.tile(np.repeat(values, 32), (64, 1)).astype('>u2')
    rgb = np.repeat(y[:, :, None], 3, axis=2)
    raw = b''.join(b'\0' + row.tobytes() for row in rgb)
    for name, trc in [('pq', 16), ('hlg', 18)]:
        data = b'\x89PNG\r\n\x1a\n' + png_chunk(b'IHDR', struct.pack('>IIBBBBB', 256, 64, 16, 2, 0, 0, 0))
        data += png_chunk(b'cICP', bytes([9, trc, 0, 1]))
        data += png_chunk(b'IDAT', zlib.compress(raw)) + png_chunk(b'IEND', b'')
        (OUT / f'16bit-{name}.png').write_bytes(data)
    base = (OUT / '10bit-sdr.heic').read_bytes()
    (OUT / 'apple-gain.heic').write_bytes(gain_heic(base, base, True))
    (OUT / 'apple-exif-gain.heic').write_bytes(gain_heic(base, base, True, exif=True))
    (OUT / 'iso-gain.heic').write_bytes(gain_heic(base, base, False))
    base = (OUT / '10bit-sdr.avif').read_bytes()
    (OUT / 'iso-gain.avif').write_bytes(gain_heic(base, base, False, avif=True).replace(b'hvc1', b'av01'))
    # A linear BT.2020 red must produce >1 R and negative G/B in linear sRGB.
    rgb = np.zeros((16, 32, 3), dtype='>u2')
    rgb[:,:,0] = 65535
    raw = b''.join(b'\0' + row.tobytes() for row in rgb)
    data = b'\x89PNG\r\n\x1a\n' + png_chunk(b'IHDR', struct.pack('>IIBBBBB',32,16,16,2,0,0,0))
    data += png_chunk(b'cICP', bytes([9,8,0,1])) + png_chunk(b'IDAT',zlib.compress(raw)) + png_chunk(b'IEND',b'')
    (OUT / 'wide-color.png').write_bytes(data)
    for limited in (False, True):
        y = np.full((16,32),512,dtype='<u2')
        u = np.zeros_like(y)
        v = np.full_like(y,1023)
        name = 'limited-yuv.avif' if limited else 'extended-yuv.avif'
        ran = 'tv' if limited else 'pc'
        cmd=[ff,'-v','error','-y','-f','rawvideo','-pixel_format','yuv444p10le','-video_size','32x16',
             '-color_range',ran,'-color_primaries','9','-color_trc','8','-colorspace','9','-i','pipe:0','-frames:v','1','-c:v','libaom-av1','-crf','0','-cpu-used','8',
             '-color_range',ran,'-color_primaries','9','-color_trc','8','-colorspace','9',str(OUT/name)]
        subprocess.run(cmd,input=y.tobytes()+u.tobytes()+v.tobytes(),check=True)
        path=OUT/name
        data=bytearray(path.read_bytes())
        off=data.index(b'nclx')+4
        data[off:off+4]=struct.pack('>HH',9,8)
        path.write_bytes(data)


if __name__ == '__main__':
    main()
