"""Check pinned third-party LUTs offline. Network, C++ and Colour are opt-in."""
import argparse
import hashlib
import itertools
import json
import math
from http.client import HTTPException
from pathlib import Path
import re
import shutil
import struct
import subprocess
import tempfile
from urllib.request import urlopen

HERE = Path(__file__).resolve().parent
ROOT = HERE.parents[1]
PROBES = struct.pack("<6f", 0.5, 0.5, 0.5, 0.8, 0.3, 0.15)


def manifest():
    rows = json.loads((HERE / "manifest.json").read_text(encoding="utf-8"))
    if not rows or len({s["filename"].casefold() for s in rows}) != len(rows):
        raise ValueError("empty manifest or duplicate filename")
    for s in rows:
        n = s["expected_grid"]
        if not re.fullmatch(r"[A-Za-z0-9][A-Za-z0-9_.-]+", s["filename"]):
            raise ValueError(s["filename"])
        prefix = "https://raw.githubusercontent.com/" + s["source"] + "/"
        if not s["url"].startswith(prefix) or not re.match(r"[0-9a-f]{40}/", s["url"][len(prefix):]):
            raise ValueError(f"source or revision mismatch: {s['url']}")
        if not ((n is None) == s["reject"] == bool(s["host_error"]) == bool(s["reject_reason"])):
            raise ValueError(f"inconsistent rejection: {s['filename']}")
        if n is not None and (n != (s["grid"] or 0) or not (2 <= n <= 65 or (n == 0 and s["size_1d"]))):
            raise ValueError(f"inconsistent grid: {s['filename']}")
    return rows


def verify_bytes(path, s):
    with path.open("rb") as f:
        if path.stat().st_size != s["bytes"] or hashlib.file_digest(f, "sha256").hexdigest() != s["sha256"]:
            raise ValueError("size or SHA-256 mismatch; not overwriting")


def fetch_missing(path, s):
    # Bound the response, verify before publishing, and never replace a concurrent download.
    path.parent.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(dir=path.parent) as tmp:
        part = Path(tmp) / "sample.part"
        with urlopen(s["url"], timeout=90) as src, part.open("xb") as out:
            while chunk := src.read(1 << 18):
                if out.tell() + len(chunk) > s["bytes"]:
                    raise ValueError("response larger than pinned file")
                out.write(chunk)
        verify_bytes(part, s)
        with part.open("rb") as src, path.open("xb") as out:
            shutil.copyfileobj(src, out)


def check_layout(path, s):
    # Independent shape check for these fixtures, not a general grading-file parser.
    grid = shaper = None
    resolve = False
    rows = 0
    is_3dl = path.suffix.lower() == ".3dl"
    with path.open("rb") as f:
        for line in f:
            fields = line.partition(b"#")[0].split()
            if not fields:
                continue
            key = fields[0]
            if is_3dl and grid is None:
                grid = len(fields)  # the first data line lists input knots
            elif key == b"LUT_3D_SIZE":
                grid = int(fields[1])
            elif key == b"LUT_1D_SIZE":
                shaper = int(fields[1])
            elif key in (b"LUT_3D_INPUT_RANGE", b"LUT_1D_INPUT_RANGE"):
                resolve = True
            elif key not in (b"TITLE", b"DOMAIN_MIN", b"DOMAIN_MAX"):
                if len(fields) != 3:
                    raise ValueError("expected three columns")
                rows += 1
    if (grid, shaper) != (s["grid"], s["size_1d"]) or rows != (grid or 0)**3 + (shaper or 0):
        raise ValueError(f"unexpected layout: 3D={grid}, 1D={shaper}, triples={rows}")
    return resolve


def run_host(exe, path, probes, error=None):
    result = subprocess.run([exe, "--cube", path], input=probes, capture_output=True, timeout=30)
    detail = result.stderr.decode(errors="replace").strip()
    if error is not None:
        if result.returncode != 1 or result.stdout or detail != error:
            raise ValueError(f"expected rejection {error!r}; got exit {result.returncode}, {detail!r}")
    elif result.returncode or len(result.stdout) != len(probes) or detail:
        raise ValueError(f"bad host response: exit {result.returncode}, {len(result.stdout)} bytes, {detail!r}")
    elif any(not 0 <= v <= 1 for v, in struct.iter_unpack("<f", result.stdout)):
        raise ValueError("non-finite or out-of-range RGB")
    return result.stdout


def diagnose_range(exe, path):
    # Test two competing interpretations on isolated copies. Neither changes the fixture.
    from colour.io import read_LUT_ResolveCube

    lut = read_LUT_ResolveCube(str(path))
    if lut.table.shape != (8, 8, 8, 3) or lut.domain.tolist() != [[0, 0, 0], [1, 1, 1]]:
        raise ValueError("Colour's handling of the orphan 1D range changed")
    raw = path.read_bytes()
    line = raw.splitlines(keepends=True)[4]
    if not line.startswith(b"LUT_1D_INPUT_RANGE"):
        raise ValueError("expected orphan range on line 5")
    with tempfile.TemporaryDirectory(dir=path.parent) as tmp:
        for label, replacement, gray in [("drop", b"", 1.0), ("rename", line.replace(b"1D", b"3D", 1), 0.299629)]:
            copy = Path(tmp) / (label + ".cube")
            copy.write_bytes(raw.replace(line, replacement, 1))
            rgb = struct.unpack("<6f", run_host(exe, copy, PROBES))
            if max(abs(v - gray) for v in rgb[:3]) > 0.25 / 255:
                raise ValueError(f"unexpected midgray after {label}: {rgb[:3]}")
            print(f"  {label} line 5: " + " ".join(f"{v:.6f}" for v in rgb))


def compare_reference(exe, path, n, resolve):
    import numpy as np
    from colour.algebra import table_interpolation_tetrahedral
    from colour.io import read_LUT_IridasCube, read_LUT_ResolveCube

    from colour.io import LUT3D

    if path.suffix.lower() == ".3dl":
        # This specific Photoshop fixture uses a uniform ramp and full-scale 12-bit RGB.
        raw = np.loadtxt(path, skiprows=4)
        if raw.max() != 4095:
            raise ValueError("unexpected 3DL depth")
        lut = LUT3D(raw.reshape(n, n, n, 3) / 4095)
    else:
        reader = read_LUT_ResolveCube if resolve else read_LUT_IridasCube
        lut = reader(str(path))
    points = np.array([*itertools.product((0, 1), repeat=3), *struct.iter_unpack("<3f", PROBES),
                       *np.random.default_rng(42).random((1024, 3))], dtype="<f4")
    expected = points.astype(np.float64)
    for table in [lut] if hasattr(lut, "table") else lut:
        if isinstance(table, LUT3D):
            if table.table.shape != (n, n, n, 3):
                raise ValueError(f"Colour grid mismatch: {table.table.shape}")
            expected = table.apply(expected, interpolator=table_interpolation_tetrahedral)
        else:
            expected = table.apply(expected)
    actual = np.frombuffer(run_host(exe, path, points.tobytes()), dtype="<f4").reshape(points.shape)
    peak = float(np.abs(actual - np.clip(expected, 0, 1)).max()) * 255
    if not math.isfinite(peak) or peak > 0.25:
        raise ValueError(f"max absolute difference {peak} exceeds 0.25 code values")
    return f"max |diff| x 255 = {peak:.6f}"


def main():
    cli = argparse.ArgumentParser(description=__doc__)
    cli.add_argument("--downloads", type=Path, default=ROOT / "build/next/phase2/downloads")
    cli.add_argument("--fetch", action="store_true", help="download missing files only, from pinned GitHub URLs")
    cli.add_argument("--host", type=Path, nargs="?", const=ROOT / "build/color-match/verify_lut.exe",
                     metavar="EXE", help="also run verify_lut --cube (default: build/color-match/verify_lut.exe)")
    cli.add_argument("--reference", action="store_true", help="with --host: compare to Colour and test line 5")
    args = cli.parse_args()
    if args.reference and not args.host:
        cli.error("--reference requires --host")
    if args.host:
        args.host = args.host.resolve()
        if not args.host.is_file():
            cli.error(f"missing host verifier: {args.host}")
    rows = manifest()
    failures = 0
    for s in rows:
        path = args.downloads / s["filename"]
        n = s["expected_grid"]
        try:
            if args.fetch and not path.exists():
                fetch_missing(path, s)
            verify_bytes(path, s)
            resolve = check_layout(path, s)
            detail = "bytes + layout"
            if args.host:
                if args.reference and n is not None:
                    detail = compare_reference(args.host, path, n, resolve)
                else:
                    run_host(args.host, path, PROBES, s["host_error"])
                    detail = s["host_error"] or "host accepted"
            if args.reference and s["reject_reason"] == "orphan_1d_input_range":
                diagnose_range(args.host, path)
            print(f"OK {path.name}: {('1D' if n == 0 else n) if n is not None else 'reject'}; {detail}", flush=True)
        except (HTTPException, OSError, ValueError, subprocess.SubprocessError) as exc:
            failures += 1
            print(f"FAIL {path.name}: {exc}", flush=True)
    print(f"{len(rows) - failures}/{len(rows)} matched")
    return int(failures != 0)


if __name__ == "__main__":
    raise SystemExit(main())
