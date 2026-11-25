"""Build synthetic JPEG gain-map fixtures. Requires Pillow, no downloaded photos."""
import io
import struct
from pathlib import Path

from PIL import Image

DEST = Path(__file__).resolve().parents[2] / "app/src/androidTest/assets/phone-formats"
XMP = b"http://ns.adobe.com/xap/1.0/\0"
ISO = b"urn:iso:std:iso:ts:21496:-1\0"


def segment(marker, payload):
    return b"\xff" + bytes([marker]) + struct.pack(">H", len(payload) + 2) + payload


def jpeg(image, **kwargs):
    out = io.BytesIO()
    image.save(out, "JPEG", quality=100, subsampling=0, **kwargs)
    return out.getvalue()


def xmp(attrs):
    return segment(0xe1, XMP + f'''<x:xmpmeta xmlns:x="adobe:ns:meta/">
<rdf:RDF xmlns:rdf="http://www.w3.org/1999/02/22-rdf-syntax-ns#">
<rdf:Description rdf:about="" xmlns:hdrgm="http://ns.adobe.com/hdr-gain-map/1.0/"
 hdrgm:Version="1.0" {attrs}/></rdf:RDF></x:xmpmeta>'''.encode('ascii'))


base = Image.new("RGB", (128, 64))
for x in range(128):
    level = 0 if x < 32 else 128 if x < 64 else 248 if x < 96 else 235
    for y in range(64):
        base.putpixel((x, y), (level,) * 3)
base_bytes = jpeg(base)
exif = Image.Exif()
exif[274] = 6
rotated = jpeg(base, exif=exif)
map_gray = jpeg(Image.new("L", (64, 32), 255))
map_rgb = jpeg(Image.new("RGB", (64, 32), (255, 128, 0)))

xmp_gain = xmp('hdrgm:GainMapMin="0" hdrgm:GainMapMax="2" hdrgm:Gamma="1" '
               'hdrgm:OffsetSDR="0" hdrgm:OffsetHDR="0.0625" '
               'hdrgm:HDRCapacityMin="0" hdrgm:HDRCapacityMax="2" hdrgm:BaseRenditionIsHDR="False"')
# ISO 21496-1: RGB, use base color space, common denominator, SDR base. Header +
# base/alternate headroom + per-channel (min, max, gamma, base offset, alternate offset).
iso_gain = segment(0xe2, ISO + struct.pack(">HHBIII", 0, 0, 0xC8, 16, 0, 32) +
                   struct.pack(">iiIii", 0, 32, 16, 0, 1) * 3)
(DEST / "ultra-hdr-adobe.jpg").write_bytes(rotated[:2] + xmp('') + rotated[2:] +
                                         map_gray[:2] + xmp_gain + map_gray[2:])
(DEST / "ultra-hdr-iso.jpg").write_bytes(base_bytes[:2] + segment(0xe2, ISO + b"\0\0\0\0") +
                                       base_bytes[2:] + map_rgb[:2] + iso_gain + map_rgb[2:])
(DEST / "ultra-hdr-sdr-control.jpg").write_bytes(base_bytes)
