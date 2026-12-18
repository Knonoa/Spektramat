"""Windows host adapter for the same default material response as StockLab.points."""

import ctypes as c
import os
import time
from pathlib import Path

D = Path(__file__).resolve().parent
for k in ("OMP_NUM_THREADS", "MKL_NUM_THREADS", "OPENBLAS_NUM_THREADS", "NUMEXPR_NUM_THREADS"):
    os.environ[k] = "1"

# Configure BLAS before importing NumPy in this and the training modules.
import numpy as np

lib = c.CDLL(str(D / "bridge.dll"))
V = c.c_void_p
lib.start.argtypes = [c.c_char_p]
lib.render.argtypes = [V, V, c.c_int, c.c_float]
lib.bands.argtypes = [V, V]
if lib.start(str(D.parents[1] / "engine/src/main/assets/engine/engine.bin").encode()) != 0:
    raise RuntimeError("Could not load the reference engine or its default materials")
F = np.float32
LIM = np.array([1.7] * 6 + [0.36, 0.23, 1.5], F)


def render(p, x, strength=1.0):
    a = np.array(x, dtype=F, order="C", copy=True)
    if a.ndim < 1 or a.shape[-1] != 3 or not a.size:
        raise ValueError("Expected nonempty RGB triples")
    if p is not None:
        p = np.ascontiguousarray(p, F)
        if p.shape != (9,) or not np.isfinite(p).all():
            raise ValueError("Expected nine finite parameters")
    if lib.render(None if p is None else p.ctypes.data, a.ctypes.data, a.size // 3, strength):
        raise ValueError(p)
    return a


def bands(p):
    a = np.empty((3, 81), F)
    p = np.ascontiguousarray(p, F)
    if p.shape != (9,):
        raise ValueError("Expected nine parameters")
    if lib.bands(p.ctypes.data, a.ctypes.data):
        raise ValueError(p)
    return a


def probes():
    return np.vstack(
        [
            np.random.default_rng(20261214).random((512, 3)),
            np.repeat(np.linspace(0, 1, 64)[:, None], 3, axis=1),
        ]
    ).astype(F)


if __name__ == "__main__":
    z = np.zeros(9, F)
    p = np.array([0.4, -0.2, 0.3, -0.5, 0.3, -0.3, 0.1, -0.10, 0.2], F)
    x = probes()
    y = render(p, x)
    for name, v in [("base", None), ("zero", z), ("same", p)]:
        t = time.perf_counter()
        a = [render(v, x) for _ in range(8)]
        print(
            name,
            "MAE255 to example",
            abs(a[0] - y).mean() * 255,
            "ms",
            (time.perf_counter() - t) * 125,
            "spread",
            np.max(np.ptp(a, axis=0)),
        )
    print("base-zero MAE255", abs(render(None, x) - render(z, x)).mean() * 255, "gray32", y[-32])
    print("peaks", bands(p).max(1))
