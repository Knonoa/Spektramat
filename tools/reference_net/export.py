"""Export the 75-64-32-9 network as a versioned, big-endian float stream."""

import argparse
import zlib
from pathlib import Path

import numpy as np

root = Path(__file__).resolve().parents[2]
parser = argparse.ArgumentParser()
parser.add_argument("weights", type=Path, nargs="?", default=Path(__file__).with_name("model.npz"))
parser.add_argument(
    "--check", action="store_true", help="Compare with the Android asset without changing it"
)
args = parser.parse_args()
shapes = {
    "mu": (75,),
    "sd": (75,),
    "scale": (9,),
    "0.weight": (64, 75),
    "0.bias": (64,),
    "2.weight": (32, 64),
    "2.bias": (32,),
    "4.weight": (9, 32),
    "4.bias": (9,),
}
raw = bytearray(b"SPN1")
with np.load(args.weights, allow_pickle=False) as w:
    for name, shape in shapes.items():
        a = w[name].astype(">f4")
        if a.shape != shape or not np.isfinite(a).all():
            raise ValueError(f"Expected finite {name} of shape {shape}")
        if name in ("sd", "scale") and (a <= 0).any():
            raise ValueError(f"Expected positive {name}")
        raw.extend(a.tobytes())
raw.extend(zlib.crc32(raw).to_bytes(4, "big"))
asset = root / "engine/src/main/assets/engine/reference-v1.bin"
if args.check:
    if asset.read_bytes() != raw:
        raise SystemExit("Packaged weights differ from this checkpoint")
    print("Verified", asset, len(raw))
else:
    asset.write_bytes(raw)
    print("Exported", asset, len(raw))
