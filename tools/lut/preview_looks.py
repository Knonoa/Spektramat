"""Show every LUT look on sample photographs, as contact sheets to look at.

Reads the .cube files the app ships, samples them the way the engine does
(tetrahedrally, from encoded sRGB to encoded sRGB) and lays them under the
untouched photographs. A development aid: it writes outside the project.

Usage: python tools/lut/preview_looks.py <photo folder> <output folder> [photo names...]
"""

import sys
from pathlib import Path

import numpy as np
from PIL import Image

ROOT = Path(__file__).resolve().parents[2]
LUTS = ROOT / "engine" / "src" / "main" / "assets" / "luts"
TILE = 320
PER_SHEET = 5


def read_cube(path):
    size, values = 0, []
    for line in path.read_text(encoding="utf-8-sig").splitlines():
        line = line.strip()
        if not line or line.startswith("#") or line[0].isalpha():
            if line.upper().startswith("LUT_3D_SIZE"):
                size = int(line.split()[1])
            continue
        values.append([float(v) for v in line.split()])
    table = np.array(values, dtype=float)
    if size < 2 or table.shape != (size ** 3, 3):
        raise SystemExit("%s is not one 3D table" % path.name)
    return size, table


def sample(n, cube, rgb):
    """The engine's sampler (lut_stock.hpp): six tetrahedra to a cell."""
    x = np.clip(rgb, 0.0, 1.0) * (n - 1)
    base = np.minimum(x.astype(int), n - 2)
    f = x - base
    at = lambda dr, dg, db: cube[(base[:, 0] + dr) * n * n + (base[:, 1] + dg) * n + (base[:, 2] + db)]
    r, g, b = f[:, 0, None], f[:, 1, None], f[:, 2, None]
    black, white = at(0, 0, 0), at(1, 1, 1)
    out = np.empty_like(black)
    cases = [
        ((r >= g) & (g >= b), at(1, 0, 0), at(1, 1, 0), r, g, b),
        ((r >= b) & (b >= g), at(1, 0, 0), at(1, 0, 1), r, b, g),
        ((b >= r) & (r >= g), at(0, 0, 1), at(1, 0, 1), b, r, g),
        ((g >= r) & (r >= b), at(0, 1, 0), at(1, 1, 0), g, r, b),
        ((g >= b) & (b >= r), at(0, 1, 0), at(0, 1, 1), g, b, r),
        ((b >= g) & (g >= r), at(0, 0, 1), at(0, 1, 1), b, g, r),
    ]
    for mask, first, second, fr, fs, ft in cases:
        value = black + (first - black) * fr + (second - first) * fs + (white - second) * ft
        out = np.where(mask, value, out)
    return np.clip(out, 0.0, 1.0)


def square(path):
    """The photograph's centre square at TILE x TILE, as encoded sRGB (n x 3)."""
    image = Image.open(path).convert("RGB")
    side = min(image.size)
    left, top = (image.width - side) // 2, (image.height - side) // 2
    image = image.crop((left, top, left + side, top + side)).resize((TILE, TILE), Image.LANCZOS)
    return np.asarray(image, dtype=float).reshape(-1, 3) / 255.0


def main():
    source, output = Path(sys.argv[1]), Path(sys.argv[2])
    names = sys.argv[3:] or ["alley", "cafe", "cat", "ginkgo", "lake", "street", "market", "bicycle"]
    photos = [square(source / (name + ".jpg")) for name in names]
    cubes = sorted(LUTS.glob("*.cube"))
    if not cubes:
        raise SystemExit("no .cube under %s: run make_look_luts.py" % LUTS)
    output.mkdir(parents=True, exist_ok=True)
    written = []
    for start in range(0, len(cubes), PER_SHEET):
        group = [("original", None)] + [(p.stem, p) for p in cubes[start:start + PER_SHEET]]
        sheet = Image.new("RGB", (TILE * len(photos), TILE * len(group)))
        for row, (_, path) in enumerate(group):
            for column, pixels in enumerate(photos):
                shown = pixels if path is None else sample(*read_cube(path), pixels)
                sheet.paste(Image.fromarray((shown.reshape(TILE, TILE, 3) * 255 + .5).astype(np.uint8)),
                            (column * TILE, row * TILE))
        target = output / ("sheet-%d.png" % (start // PER_SHEET + 1))
        sheet.save(target)
        written.append((target.name, [name for name, _ in group]))
    for name, rows in written:
        print("%s: %s" % (name, " | ".join(rows)))


if __name__ == "__main__":
    main()
