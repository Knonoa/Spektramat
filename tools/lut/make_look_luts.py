"""The LUT looks the app ships, as .cube files with a .json beside each.

A look is written here as rendering data, the way a film rendering is laid out
in the grading tools that keep one per stock: a matrix in linear light, three
characteristic curves (one a channel), a tone curve on the luminance, and
slices along the hue for the palette -- how much each hue's colour moves,
shifts and lightens. The generic looks add chroma and split-tone tints in
OKLab and gradient maps for the toned monochrome ones. From that a colour
table is baked, encoded sRGB in and out, and the engine wears it (lut_stock.hpp).

The film looks are this project's own approximations of stocks the spectral
engine has no data for, drawn from each stock's published character; nothing
is sampled from another program, so every file under assets/luts is this
project's own. (The folder is for looks you may ship: add a .cube there only
when its licence lets you.)

The engine reads each file as a stock called lut:<file name>. The sidecar
says what the table cannot: the look's grain and whether it is monochrome.
Usage: python tools/lut/make_look_luts.py [--check]
  --check  fail when a file on disk would come out differently; write nothing
"""

import argparse
import json
import math
import sys
from pathlib import Path

import numpy as np

DEST = Path(__file__).resolve().parents[2] / "engine" / "src" / "main" / "assets" / "luts"
SIZE = 33

# ---- sRGB and OKLab (Björn Ottosson's matrices)


def decode(code):
    code = np.clip(code, 0.0, 1.0)
    return np.where(code <= 0.04045, code / 12.92, ((code + 0.055) / 1.055) ** 2.4)


def encode(linear):
    linear = np.clip(linear, 0.0, 1.0)
    return np.where(linear <= 0.0031308, 12.92 * linear, 1.055 * linear ** (1 / 2.4) - 0.055)


_TO_LMS = np.array([[0.4122214708, 0.5363325363, 0.0514459929],
                    [0.2119034982, 0.6806995451, 0.1073969566],
                    [0.0883024619, 0.2817188376, 0.6299787005]])
_TO_LAB = np.array([[0.2104542553, 0.7936177850, -0.0040720468],
                    [1.9779984951, -2.4285922050, 0.4505937099],
                    [0.0259040371, 0.7827717662, -0.8086757660]])
_FROM_LAB = np.linalg.inv(_TO_LAB)
_FROM_LMS = np.linalg.inv(_TO_LMS)


def to_lab(linear):
    """Linear sRGB (n x 3) to OKLab (n x 3)."""
    return np.cbrt(linear @ _TO_LMS.T) @ _TO_LAB.T


def from_lab(lab):
    """OKLab (n x 3) back to linear sRGB."""
    return ((lab @ _FROM_LAB.T) ** 3) @ _FROM_LMS.T


def rgb_to_hsv(code):
    """Hue in degrees (n,), saturation and value (n,)."""
    red, green, blue = code[:, 0], code[:, 1], code[:, 2]
    top, bottom = code.max(axis=1), code.min(axis=1)
    spread = top - bottom
    hue = np.zeros_like(top)
    elsewhere = spread > 1e-6
    at = elsewhere & (top == red)
    hue[at] = ((green - blue)[at] / spread[at]) % 6
    at = elsewhere & (top == green)
    hue[at] = (blue - red)[at] / spread[at] + 2
    at = elsewhere & (top == blue)
    hue[at] = (red - green)[at] / spread[at] + 4
    saturation = np.where(top > 1e-6, spread / np.maximum(top, 1e-6), 0.0)
    return hue * 60, saturation, top


def hsv_to_rgb(hue, saturation, value):
    hue = (hue % 360) / 60
    sector = np.floor(hue).astype(int) % 6
    fraction = hue - np.floor(hue)
    low = value * (1 - saturation)
    falling = value * (1 - saturation * fraction)
    rising = value * (1 - saturation * (1 - fraction))
    red = np.choose(sector, [value, falling, low, low, rising, value])
    green = np.choose(sector, [rising, value, value, falling, low, low])
    blue = np.choose(sector, [low, low, rising, value, value, falling])
    return np.stack([red, green, blue], axis=1)


def hue_weight(hue, centre, half_width):
    """One at the slice's centre, a raised cosine to nothing at its edge."""
    distance = np.abs((hue - centre + 180) % 360 - 180)
    return np.where(distance < half_width, np.cos(np.pi / 2 * distance / half_width) ** 2, 0.0)


# ---- curves


def curve(x, points):
    """A monotone cubic through [points] (x, y in 0..1), held flat past either end."""
    xs, ys = np.array([p[0] for p in points], dtype=float), np.array([p[1] for p in points], dtype=float)
    x = np.clip(x, xs[0], xs[-1])
    gaps, slopes = np.diff(xs), np.diff(ys) / np.diff(xs)
    m = np.zeros(len(xs))
    m[0], m[-1] = slopes[0], slopes[-1]
    for i in range(1, len(xs) - 1):
        m[i] = 0.0 if slopes[i - 1] * slopes[i] <= 0 else (slopes[i - 1] + slopes[i]) / 2
    for i in range(len(xs) - 1):   # Fritsch and Carlson: no overshoot between the points
        if slopes[i] == 0:
            m[i] = m[i + 1] = 0.0
        else:
            a, b = m[i] / slopes[i], m[i + 1] / slopes[i]
            total = a * a + b * b
            if total > 9:
                factor = 3 / math.sqrt(total)
                m[i], m[i + 1] = factor * a * slopes[i], factor * b * slopes[i]
    index = np.clip(np.searchsorted(xs, x, side="right") - 1, 0, len(xs) - 2)
    t = (x - xs[index]) / gaps[index]
    return ((2 * t ** 3 - 3 * t ** 2 + 1) * ys[index] + (t ** 3 - 2 * t ** 2 + t) * gaps[index] * m[index]
            + (-2 * t ** 3 + 3 * t ** 2) * ys[index + 1] + (t ** 3 - t ** 2) * gaps[index] * m[index + 1])


def luma(code):
    return 0.2126 * code[:, 0] + 0.7152 * code[:, 1] + 0.0722 * code[:, 2]


def tone(code, points):
    """The encoded luminance follows the curve; hue and saturation stay as they were."""
    y = luma(code)
    target = curve(y, points)
    # near black a scale cannot lift, so the difference is added there instead
    blend = np.clip((y - 0.03) / 0.05, 0, 1)
    blend = blend * blend * (3 - 2 * blend)
    scaled = code * (target / np.maximum(y, 1e-6))[:, None]
    lifted = code + (target - y)[:, None]
    return scaled * blend[:, None] + lifted * (1 - blend)[:, None]


# ---- the rendering data of a film look


def stock(code, matrix=None, curves=None, luminance=None, slices=(), saturation=1.0):
    """Encoded sRGB through a stock's rendering data and back.

    `matrix`: 3 x 3 in linear light, the film's layers against the scene's dyes.
    `curves`: r, g, b: a characteristic curve for each channel, encoded.
    `luminance`: the luminance's curve, encoded.
    `slices`: (hue centre in degrees, half width, saturation gain, hue shift, lightness gain).
    `saturation`: the whole palette's gain.
    """
    if matrix is not None:
        code = encode(decode(code) @ np.array(matrix, dtype=float).T)
    if curves:
        # a channel left out keeps a straight line
        code = np.stack([curve(code[:, c], curves.get("rgb"[c], ((0, 0), (1, 1)))) for c in range(3)], axis=1)
    if luminance:
        code = tone(code, luminance)
    if saturation != 1.0 or slices:
        hue, sat, value = rgb_to_hsv(code)
        gain, shift, light = np.ones_like(sat), np.zeros_like(hue), np.zeros_like(value)
        for centre, half_width, saturation_gain, hue_shift, lightness_gain in slices:
            weight = hue_weight(hue, centre, half_width)
            gain = gain * (1 + saturation_gain * weight)
            shift = shift + hue_shift * weight
            light = light + lightness_gain * weight
        code = hsv_to_rgb(hue + shift, np.clip(sat * gain * saturation, 0, 1), np.clip(value * (1 + light), 0, 1))
    return code


def graded(code, chroma=1.0, shadows=None, highlights=None):
    """Chroma and split-tone tints in OKLab: `shadows` and `highlights` are (a, b) at their end."""
    lab = to_lab(decode(code)).copy()
    light, a, b = lab[:, 0], lab[:, 1] * chroma, lab[:, 2] * chroma
    if shadows:
        weight = np.clip(1 - light / 0.6, 0, 1) ** 1.5
        a, b = a + shadows[0] * weight, b + shadows[1] * weight
    if highlights:
        weight = np.clip((light - 0.4) / 0.6, 0, 1) ** 1.2
        a, b = a + highlights[0] * weight, b + highlights[1] * weight
    lab[:, 1], lab[:, 2] = a, b
    return encode(from_lab(lab))


def toned(code, stops, contrast=None):
    """A monochrome look: the luminance mapped along a gradient of linear RGB [stops]."""
    y = curve(luma(code), contrast) if contrast else luma(code)
    linear = np.stack([curve(y, [(at, colour[c]) for at, colour in stops]) for c in range(3)], axis=1)
    return encode(linear)


def monochrome(code, luminance=None, gradient=None, by_hue=()):
    """A black-and-white stock: the luminance, toned along `gradient` (linear RGB stops) if it has one.

    `by_hue`: (hue centre, half width, gain). A colour's weight in the luminance
    grows by its gain, the way a film's sensitivity to that part of the spectrum
    would make it: the infrared stock renders foliage light and sky dark.
    """
    y = luma(code)
    if by_hue:
        hue, saturation, _ = rgb_to_hsv(code)
        for centre, half_width, gain in by_hue:
            y = y * (1 + gain * hue_weight(hue, centre, half_width) * saturation)
    y = np.clip(curve(y, luminance) if luminance else y, 0, 1)
    if gradient is None:
        return np.stack([y, y, y], axis=1)
    return encode(np.stack([curve(y, [(at, colour[c]) for at, colour in gradient]) for c in range(3)], axis=1))


# ---- the generic looks, each a function of encoded sRGB (n x 3) and back


def faded_print(code):
    """A colour print left thirty years in daylight: lifted, flat blacks, yellowed highlights."""
    return graded(tone(code, [(0, 0.07), (0.25, 0.27), (0.5, 0.52), (0.8, 0.80), (1, 0.92)]),
                  chroma=0.78, shadows=(0.0, -0.010), highlights=(0.012, 0.034))


def bleach_bypass(code):
    """Silver left in the print: the luminance is blended back in, so contrast rises and colour drains."""
    y = luma(code)[:, None]
    metal = code * 0.74 + y * 0.26
    return graded(tone(metal, [(0, 0), (0.18, 0.12), (0.5, 0.52), (0.82, 0.90), (1, 1)]), chroma=0.68)


def cross_process(code):
    """Negative film in slide chemistry: blue blacks, yellow highlights, a neutral middle, too much colour."""
    return stock(code, curves=dict(r=[(0, 0), (0.25, 0.21), (0.5, 0.51), (0.75, 0.80), (1, 1)],
                                   g=[(0, 0.045), (0.5, 0.50), (1, 0.94)],
                                   b=[(0, 0.17), (0.25, 0.29), (0.5, 0.50), (0.75, 0.66), (1, 0.80)]),
                 saturation=1.18)


def teal_orange(code):
    """The grade of a hundred film posters: teal shadows, orange light, slightly lifted."""
    return graded(tone(code, [(0, 0.03), (0.18, 0.16), (0.5, 0.5), (0.85, 0.87), (1, 1)]),
                  chroma=0.95, shadows=(-0.045, -0.055), highlights=(0.035, 0.030))


def push_two(code):
    """Two stops of push-processing: harder contrast, a magenta lean in the shadows, colour pushed along."""
    return graded(tone(code, [(0, 0), (0.10, 0.07), (0.5, 0.53), (0.9, 0.94), (1, 1)]),
                  chroma=1.12, shadows=(0.010, -0.004))


def matte_lift(code):
    """Black raised to dark grey and nothing else: the matte finish of a screen print."""
    return graded(tone(code, [(0, 0.095), (0.25, 0.27), (0.5, 0.52), (1, 0.955)]), chroma=0.95)


def instant_pastel(code):
    """Integral film a minute after the shutter: soft, creamy highlights, greenish shade, gentle colour."""
    return graded(tone(code, [(0, 0.045), (0.25, 0.22), (0.5, 0.46), (0.8, 0.76), (1, 0.93)]),
                  chroma=0.72, shadows=(-0.012, 0.004), highlights=(0.006, 0.030))


def sepia(code):
    return toned(code, [(0, (0.012, 0.0075, 0.0045)), (0.2, (0.06, 0.038, 0.022)), (0.45, (0.26, 0.175, 0.105)),
                        (0.7, (0.58, 0.44, 0.285)), (1, (0.97, 0.90, 0.76))])


def selenium(code):
    return toned(code, [(0, (0.012, 0.011, 0.016)), (0.3, (0.13, 0.125, 0.15)), (0.6, (0.45, 0.44, 0.48)),
                        (1, (0.97, 0.97, 0.98))])


def cyanotype(code):
    return toned(code, [(0, (0.004, 0.012, 0.07)), (0.3, (0.02, 0.08, 0.30)), (0.6, (0.15, 0.38, 0.66)),
                        (0.85, (0.62, 0.80, 0.90)), (1, (0.96, 0.97, 0.94))],
                contrast=[(0, 0), (0.2, 0.12), (0.5, 0.52), (0.8, 0.86), (1, 1)])


GENERIC = [
    ("faded_print", "Faded Print", faded_print, False),
    ("bleach_bypass", "Bleach Bypass", bleach_bypass, False),
    ("cross_process", "Cross Process", cross_process, False),
    ("teal_orange", "Teal & Orange", teal_orange, False),
    ("push_two", "Push +2", push_two, False),
    ("matte_lift", "Matte Lift", matte_lift, False),
    ("instant_pastel", "Instant Pastel", instant_pastel, False),
    ("sepia", "Sepia", sepia, True),
    ("selenium", "Selenium", selenium, True),
    ("cyanotype", "Cyanotype", cyanotype, True),
]

# ---- stocks the spectral engine has no data for: their rendering data, from each one's character.
# grain is (amount, size on a 3000-pixel 35 mm frame, how much two channels' grain agree); a colour
# negative's agree by about .7, a black-and-white stock's is one grain. The slides are finer.

FILMS = [
    # ---- colour negative
    dict(file="fuji_superia_400", title="Fuji Superia 400", grain=(0.7, 0.9, 0.7),
         # the famous green: the shade leans green, greens stay bright, magentas quiet down
         curves=dict(r=[(0, 0), (.5, .49), (1, 1)], g=[(0, .03), (.5, .52), (1, 1)], b=[(0, 0), (.5, .49), (1, 1)]),
         tone=[(0, 0), (.25, .23), (.5, .5), (.75, .77), (1, 1)],
         slices=[(120, 50, .12, 0, 0), (185, 25, .05, 0, 0), (10, 40, .05, 0, 0), (320, 40, -.08, 0, 0)], saturation=1.05),
    dict(file="fuji_superia_800", title="Fuji Superia 800", grain=(1.1, 1.25, 0.7),
         curves=dict(r=[(0, 0), (.5, .485), (1, 1)], g=[(0, .045), (.5, .53), (1, 1)], b=[(0, 0), (.5, .485), (1, 1)]),
         tone=[(0, 0), (.22, .19), (.5, .5), (.8, .82), (1, 1)],
         slices=[(120, 50, .14, 0, 0), (185, 25, .06, 0, 0), (320, 40, -.10, 0, 0)], saturation=1.06),
    dict(file="kodak_royal_gold_400", title="Kodak Royal Gold 400", grain=(0.9, 1.1, 0.7),
         # the consumer film of the nineties: golden, saturated, a little contrasty
         curves=dict(r=[(0, 0), (.5, .52), (1, 1)], g=[(0, 0), (.5, .50), (1, 1)], b=[(0, 0), (.45, .42), (1, .97)]),
         tone=[(0, 0), (.2, .16), (.5, .51), (.8, .85), (1, 1)],
         slices=[(10, 40, .12, 0, 0), (32, 22, .10, 0, 0), (55, 18, .08, 0, 0), (225, 40, .10, 0, 0)], saturation=1.10),
    dict(file="kodak_color_plus_200", title="Kodak Color Plus 200", grain=(0.8, 1.1, 0.7),
         # the cheap roll: warm, soft, a touch flat
         curves=dict(r=[(0, .01), (.5, .51), (1, 1)], g=[(0, .005), (.5, .50), (1, 1)], b=[(0, .02), (.5, .47), (1, .95)]),
         tone=[(0, .02), (.5, .49), (1, .96)], saturation=0.96),
    dict(file="agfa_ultra_100", title="Agfa Ultra 100", grain=(0.6, 0.8, 0.7),
         # the landscape film that went past vivid: reds, greens and blues all the way
         tone=[(0, 0), (.2, .16), (.5, .5), (.8, .85), (1, 1)],
         slices=[(8, 40, .15, 0, 0), (228, 40, .15, 0, 0), (125, 45, .12, 0, 0)], saturation=1.30),
    dict(file="fuji_fp_100c", title="Fuji FP-100C", grain=(0.5, 1.0, 0.7),
         # peel-apart instant: green-cyan shade, cream highlights, reds that never shout
         curves=dict(r=[(0, 0), (.5, .49), (1, .95)], g=[(0, .04), (.5, .50), (1, .97)], b=[(0, .06), (.5, .50), (1, .93)]),
         tone=[(0, .04), (.5, .47), (1, .92)], slices=[(8, 35, -.10, 0, 0), (110, 40, -.05, 0, 0)], saturation=0.85),
    dict(file="polaroid_sx_70", title="Polaroid SX-70", grain=(0.5, 1.1, 0.7),
         # the dreamy one: soft, warm cream light, blue shade that never gets deep
         curves=dict(r=[(0, .02), (.5, .50), (1, .96)], g=[(0, .03), (.5, .51), (1, .95)], b=[(0, .05), (.5, .47), (1, .82)]),
         tone=[(0, .05), (.3, .29), (.6, .60), (1, .90)], saturation=0.80),
    dict(file="lomochrome_purple", title="LomoChrome Purple", grain=None,
         # false colour: foliage goes pink and violet, sky goes green, skin stays warm
         slices=[(115, 60, 1.2, 170, .05), (75, 20, .6, 120, 0), (50, 20, .4, -20, .05), (12, 25, .1, 0, .05),
                 (225, 45, .2, -120, .05), (185, 20, .2, -70, 0)],
         tone=[(0, 0), (.25, .22), (.5, .5), (.8, .83), (1, 1)]),
    # ---- slide
    dict(file="fuji_astia_100f", title="Fuji Astia 100F", grain=(0.35, 0.7, 0.7),
         # the portrait slide: gentle contrast, muted colour, skin left smooth
         curves=dict(r=[(0, .005), (.5, .505), (1, 1)], b=[(0, .005), (.5, .492), (1, .995)]),
         tone=[(0, .02), (.25, .25), (.5, .50), (.75, .76), (1, .99)],
         slices=[(15, 35, -.05, 0, 0), (32, 20, .02, 0, 0)], saturation=0.88),
    dict(file="fuji_provia_400x", title="Fuji Provia 400X", grain=(0.8, 1.0, 0.7),
         # the faster Provia: cooler, contrastier, colour turned up
         curves=dict(b=[(0, .005), (.5, .505), (1, 1)]), tone=[(0, 0), (.22, .19), (.5, .51), (.8, .83), (1, 1)], saturation=1.08),
    dict(file="kodak_elite_chrome_ebx", title="Kodak Elite Chrome EBX", grain=(0.6, 0.8, 0.7),
         # the consumer slide with the colour turned well up and cyan in the shade
         curves=dict(r=[(0, 0), (.5, .49), (1, 1)], g=[(0, .015), (.5, .505), (1, 1)], b=[(0, .03), (.5, .51), (1, 1)]),
         tone=[(0, 0), (.2, .17), (.5, .5), (.8, .84), (1, 1)], slices=[(10, 40, .10, 0, 0), (228, 40, .10, 0, 0)], saturation=1.22),
    # ---- black and white
    dict(file="ilford_fp4_plus_125", title="Ilford FP4 Plus", grain=(0.55, 0.75, 1.0),
         grey=dict(tone=[(0, 0), (.25, .23), (.5, .5), (.75, .77), (1, 1)])),
    dict(file="ilford_delta_3200", title="Ilford Delta 3200", grain=(1.5, 2.3, 1.0),
         grey=dict(tone=[(0, 0), (.18, .12), (.5, .52), (.85, .90), (1, 1)],
                   gradient=[(0, (0.004, 0.004, 0.005)), (.5, (0.17, 0.172, 0.18)), (1, (0.96, 0.965, 0.975))])),
    dict(file="kodak_plus_x_125", title="Kodak Plus-X Pan", grain=(0.5, 0.8, 1.0),
         grey=dict(tone=[(0, 0), (.25, .22), (.5, .49), (.75, .76), (1, .99)])),
    dict(file="fomapan_400", title="Fomapan 400", grain=(1.2, 1.6, 1.0),
         grey=dict(tone=[(0, .03), (.3, .28), (.6, .60), (1, .95)],
                   gradient=[(0, (0.010, 0.010, 0.009)), (.5, (0.17, 0.172, 0.165)), (1, (0.96, 0.965, 0.95))])),
    dict(file="ilford_pan_f_plus_50", title="Ilford Pan F Plus", grain=(0.35, 0.65, 1.0),
         grey=dict(tone=[(0, 0), (.2, .16), (.5, .51), (.8, .85), (1, 1)])),
    dict(file="kodak_hie", title="Kodak HIE Infrared", grain=(1.4, 1.9, 1.0),
         # the infrared film: foliage glows, sky goes dark, skin lights up
         grey=dict(tone=[(0, 0), (.2, .15), (.5, .53), (.85, .92), (1, 1)],
                   by_hue=[(120, 70, .55), (60, 20, .25), (10, 30, .15), (225, 50, -.45), (185, 25, -.25), (310, 30, -.10)])),
]


def film_look(data):
    def look(code):
        if "grey" not in data:
            return stock(code, curves=data.get("curves"), luminance=data.get("tone"), slices=data.get("slices", ()),
                         saturation=data.get("saturation", 1.0))
        grey = data["grey"]
        return monochrome(code, luminance=grey.get("tone"), gradient=grey.get("gradient"), by_hue=grey.get("by_hue", ()))
    return look


def every_look():
    """(file name, title, the look, monochrome, grain or None), generic looks first, then the stocks."""
    for file, title, look, mono in GENERIC:
        yield file, title, look, mono, None
    for data in FILMS:
        yield data["file"], data["title"], film_look(data), "grey" in data, data["grain"]


def cube_text(name, title, look):
    values = np.arange(SIZE) / (SIZE - 1)
    grid = np.stack(np.meshgrid(values, values, values, indexing="ij"), axis=-1).reshape(-1, 3)
    out = np.clip(look(grid), 0.0, 1.0)
    if not np.isfinite(out).all():
        raise SystemExit("%s: a non-finite value in the cube" % name)
    lines = ['TITLE "%s"' % title,
             "# Spektramat LUT look, written by tools/lut/make_look_luts.py from this project's own rendering data.",
             "LUT_3D_SIZE %d" % SIZE, "DOMAIN_MIN 0 0 0", "DOMAIN_MAX 1 1 1"]
    lines += ["%.5f %.5f %.5f" % (r, g, b) for r, g, b in out]
    return "\n".join(lines) + "\n"


def sidecar_text(mono, grain):
    side = {"monochrome": bool(mono)}
    if grain is None:
        side["grain"] = {"amount": 0}
    else:
        side["grain"] = {"amount": grain[0], "size": grain[1], "colour": grain[2]}
    return json.dumps(side, indent=1) + "\n"


def main():
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument("--check", action="store_true", help="fail when a file on disk would differ; write nothing")
    args = parser.parse_args()
    stale = []
    for name, title, look, mono, grain in every_look():
        cube = cube_text(name, title, look)
        side = sidecar_text(mono, grain)
        if args.check:
            for suffix, text in (("cube", cube), ("json", side)):
                path = DEST / ("%s.%s" % (name, suffix))
                if not path.is_file() or path.read_text(encoding="utf-8").replace("\r\n", "\n") != text:
                    stale.append(path.name)
            continue
        DEST.mkdir(parents=True, exist_ok=True)
        (DEST / (name + ".cube")).write_text(cube, encoding="utf-8", newline="\n")
        (DEST / (name + ".json")).write_text(side, encoding="utf-8", newline="\n")
        print("wrote %s.cube (%d bytes) and .json" % (name, len(cube)))
    if args.check:
        if stale:
            print("LUT looks out of date: " + ", ".join(stale))
            return 1
        print("LUT looks up to date: %d looks" % len(list(every_look())))
    return 0


if __name__ == "__main__":
    sys.exit(main())
