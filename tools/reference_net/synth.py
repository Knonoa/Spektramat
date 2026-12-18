"""Generate disjoint style splits; the six scenes for a style never cross splits."""

import time

from bench import D, F, np, render

SEED = 4121401
K = 512
M = 6
SIZES = (512, 64, 24)
SCALE = np.array([0.55] * 6 + [0.16, 0.09, 0.35], F)


def style(r):
    tint = r.uniform(-0.70, 0.70, (1, 2))
    split = r.uniform(-0.60, 0.60, (1, 2))
    ratios = tint + np.array([[-1.0], [0.0], [1.0]]) * split + r.uniform(-0.30, 0.30, (3, 2))
    return np.r_[
        ratios.ravel(), r.uniform(-0.25, 0.27), r.uniform(-0.16, 0.09), r.uniform(-0.60, 0.60)
    ].astype(F)


def scene(r, k=K):
    # Encoded palette clouds, independent scene cast, achromatic component and lighting modes.
    n = int(r.integers(4, 11))
    weights = r.dirichlet(np.full(n, 1.4))
    ix = r.choice(n, k, p=weights)
    mu = r.uniform(0.33, 0.67)
    spread = r.uniform(0.12, 0.28)
    centers = r.normal(mu, spread * 0.75, n)
    v = r.normal(centers[ix], spread * 0.75, k)
    v = 0.5 + 0.52 * np.tanh((v - 0.5) * 2.25)
    s = r.uniform(0.055, 0.185)
    palette = r.normal(0.0, s, (n, 3))
    c = palette[ix] + r.normal(0.0, s * 0.48, (k, 3))
    neutral = r.random(k) < r.uniform(0.10, 0.32)
    c[neutral] = r.normal(0.0, 0.015, (neutral.sum(), 3))
    c += r.normal(0.0, 0.034, (1, 3))
    c -= c.mean(1, keepdims=True)
    return np.clip(v[:, None] + c * (0.25 + 1.7 * np.minimum(v, 1 - v))[:, None], 0, 1).astype(F)


def group(d, i, fn=scene):
    def r(j):
        return np.random.default_rng([SEED, d, i, j])

    return style(r(0)), np.stack([fn(r(j + 1)) for j in range(M)])


def create():
    t = time.perf_counter()
    for d, n in enumerate(SIZES):
        rows = []
        for i in range(n):
            p, x = group(d, i)
            y = render(p, x)
            rows.append((p, x, y))
        p, x, y = map(np.stack, zip(*rows))
        np.savez(D / f"split{d}.npz", p=p, source=x, target=y)
        print(
            "split",
            d,
            p.shape,
            x.shape,
            "encoded input and output ranges",
            x.min(),
            x.max(),
            y.min(),
            y.max(),
            "seconds since start",
            time.perf_counter() - t,
            flush=True,
        )


if __name__ == "__main__":
    create()
