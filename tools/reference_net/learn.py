"""Fit v1 on synthetic styles, then evaluate the first scene of each held-out style."""

import copy
import hashlib
import sys
import time

from bench import LIM, D, F, np, probes, render
from synth import SCALE, SIZES, K, M

TRAIN_SEED = 1472


def u8(y):
    return np.rint(np.clip(y, 0, 1) * 255.0).astype(np.uint8)


def features(y8):
    # rank bands; opponent histograms in 8-bit code units, smoothed local mode
    t = y8.astype(np.float64)
    l = t @ np.array([0.2126, 0.7152, 0.0722])
    order = np.argsort(l, kind="stable")
    v = t[:, [0, 2]] - t[:, [1]]
    rows = []
    for ix in np.array_split(order, 5):
        z = v[ix]
        a = l[ix]
        bins = np.clip((z + 259) // 8, 0, 64).astype(np.int32)
        h = np.bincount(bins[:, 0] * 65 + bins[:, 1], minlength=4225).reshape(65, 65)
        for axis in (0, 1):
            h = 2 * h + np.roll(h, 1, axis) + np.roll(h, -1, axis)
        peak = np.array(np.unravel_index(h.argmax(), h.shape)) * 8 - 255
        w = np.exp(-np.sum((z - peak) ** 2, axis=1) / (2 * 10**2))
        center = w @ z / max(1e-8, w.sum())
        rows.extend(
            [
                a.mean(),
                a.std(),
                *z.mean(0),
                *z.std(0),
                *np.quantile(z, [0.1, 0.5, 0.9], axis=0).ravel(),
                *center,
                w.mean(),
            ]
        )
    return np.asarray(rows, F)


LINEAR = np.arange(256) / 255.0
LINEAR = np.where(LINEAR <= 0.04045, LINEAR / 12.92, ((LINEAR + 0.055) / 1.055) ** 2.4)


def classic(y8):
    rgb = LINEAR[y8]
    l = rgb @ np.array([0.2126, 0.7152, 0.0722])
    ok = (l >= 0.001) & (l <= 0.995)
    rgb = rgb[ok]
    n = len(rgb)
    if not n or n < len(y8) // 200:
        raise ValueError("no midtones")
    bins = (np.sqrt(l[ok]) * 255).astype(int)
    hist = np.bincount(bins, minlength=256)
    acc = np.cumsum(hist)
    m = rgb.max(1)
    sat = (m - rgb.min(1)) / (m + 0.015)
    w = 1 / (1 + 3 * sat**2)
    q = np.searchsorted(acc, [0.05 * n, 0.95 * n])
    span = (q[1] - q[0]) / 255
    rank = (acc - 0.5 * hist) / n
    votes = np.maximum(0.0, 1 - abs(3 * rank[bins, None] - [0.5, 1.5, 2.5])) + 0.04
    sums = (votes * (w / (m + 0.015))[:, None]).T @ rgb
    return np.r_[(sums / sums.max(1, keepdims=True)).ravel(), span, sat @ w / w.sum()].astype(F)


def p_classic(stats):
    # combine colors first, not logs. First 9 entries are 3 linear normalized RGB triples.
    c = np.maximum(stats[..., :9].reshape(*stats.shape[:-1], 3, 3), 1.0e-12)
    v = np.log(c[..., [0, 2]] / c[..., [1]]).reshape(*stats.shape[:-1], 6)
    return np.concatenate(
        (v, stats[..., 9:] - [0.64, 0.23], np.zeros_like(stats[..., :1])), axis=-1
    ).astype(F)


def read(d):
    with np.load(D / f"split{d}.npz", allow_pickle=False) as s:
        p = s["p"]
        y = u8(s["target"])
        x = np.array([[features(j) for j in i] for i in y])
        return p, x


def train():
    import torch
    from torch import nn

    torch.manual_seed(TRAIN_SEED)
    torch.set_num_threads(1)
    torch.set_num_interop_threads(1)
    torch.use_deterministic_algorithms(True)
    t = time.perf_counter()
    p, x = read(0)
    q, v = read(1)
    mu = x.mean((0, 1))
    sd = x.std((0, 1)).clip(1.0e-5)

    def batches(x, p):
        return torch.from_numpy(((x - mu) / sd).clip(-5, 5).reshape(-1, len(mu))), torch.from_numpy(
            np.repeat(p / SCALE, M, axis=0)
        )

    x, p = batches(x, p)
    v, q = batches(v, q)
    model = nn.Sequential(
        nn.Linear(len(mu), 64), nn.ReLU(), nn.Linear(64, 32), nn.ReLU(), nn.Linear(32, 9)
    )
    opt = torch.optim.AdamW(model.parameters(), lr=0.002, weight_decay=0.01)
    best = float("inf")
    t1 = time.perf_counter()
    for epoch in range(1, 81):
        for i in torch.randperm(len(x)).split(128):
            opt.zero_grad()
            loss = (model(x[i]) - p[i]).square().mean()
            loss.backward()
            opt.step()
        with torch.no_grad():
            val = (model(v) - q).square().mean().item()
        if val < best:
            best = val
            chosen = epoch
            state = copy.deepcopy(model.state_dict())
    model.load_state_dict(state)
    weights = {k: a.numpy() for k, a in state.items()}
    weights.update(mu=mu, sd=sd, scale=SCALE)
    np.savez(D / "model.npz", **weights)
    with torch.no_grad():
        ref = (model(v).numpy() * SCALE).clip(-LIM, LIM)
        err = np.max(abs(ref - forward(v.numpy() * sd + mu, weights)))
    print(
        "torch",
        torch.__version__,
        "params",
        sum(a.numel() for a in model.parameters()),
        "seed",
        TRAIN_SEED,
        "chosen",
        chosen,
        "val MSE",
        best,
        "train sec",
        time.perf_counter() - t1,
        "total w/feat",
        time.perf_counter() - t,
        "max pytorch-numpy",
        err,
        flush=True,
    )


def forward(x, w):
    h = ((x - w["mu"]) / w["sd"]).clip(-5, 5)
    for i in ("0", "2", "4"):
        h = h @ w[i + ".weight"].T + w[i + ".bias"]
        if i != "4":
            h = np.maximum(h, 0.0)
    return (h * w["scale"]).clip(-LIM, LIM)


def load():
    with np.load(D / "model.npz") as m:
        return dict(m)


def predict(y, w):
    y8 = u8(y)
    return forward(features(y8), w), p_classic(classic(y8))


def deliver():
    if not __debug__:
        raise RuntimeError("Consistency checks require Python without -O")
    w = load()
    test_size = SIZES[2]
    with np.load(D / "split2.npz", allow_pickle=False) as s:
        y = s["target"][:, 0].copy()
        net, cl = map(np.stack, zip(*(predict(z, w) for z in y)))
        p = s["p"]
        x = s["source"][:, 0].copy()
    pack = {
        "p_true": p,
        "p_net": net,
        "p_classic": cl.clip(-LIM, LIM),
        "p_classic_raw": cl,
        "source": x,
        "target": y,
    }
    for k, a in pack.items():
        assert a.dtype == F and a.flags.c_contiguous and np.isfinite(a).all()
        if k.startswith("p_"):
            assert a.shape == (test_size, 9) and (k.endswith("raw") or (abs(a) <= LIM).all())
        else:
            assert a.shape == (test_size, K, 3) and 0 <= a.min() <= a.max() <= 1
    assert len(np.unique(x, axis=0)) == len(np.unique(p, axis=0)) == test_size
    parity = np.max(abs(y - np.stack([render(q, z) for q, z in zip(p, x)])))
    assert parity < 1.0e-5
    b = D / "joint.npz"
    if b.exists():
        with np.load(b, allow_pickle=False) as saved:
            for k, v in pack.items():
                assert np.array_equal(saved[k], v), k
        print("identical arrays; not changing delivery")
    else:
        a = D / "joint.tmp.npz"
        np.savez(a, **pack)
        with np.load(a, allow_pickle=False) as saved:
            for k, v in pack.items():
                assert np.array_equal(saved[k], v)
        a.rename(b)
    print(
        "ready",
        hashlib.sha256(b.read_bytes()).hexdigest(),
        "max source rerender delta",
        parity,
        "classic clipped rows",
        np.sum(np.any(abs(cl) > LIM, axis=1)),
        flush=True,
    )
    z = probes()
    true = np.stack([render(q, z) for q in p])
    for k, params in [
        ("parent", [None] * test_size),
        ("zero", np.zeros_like(p)),
        ("classic_raw", cl),
        ("net", net),
    ]:
        err = 255 * abs(np.stack([render(q, z) for q in params]) - true).mean((1, 2))
        print(k, err.mean(), np.median(err), err.max(), flush=True)


if __name__ == "__main__":
    if "--deliver-only" not in sys.argv:
        train()
    deliver()
