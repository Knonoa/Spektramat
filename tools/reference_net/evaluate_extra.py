"""Verify packaged SPN1s, or score an isolated train_extra run on synthetic styles."""

import argparse
import csv
import hashlib
import json
import multiprocessing as mp
import os
import re
import sys
import tempfile
import zlib
from pathlib import Path

from train_extra import ASSETS, ENGINE_SHA, FILMS, HERE, PAPER, WORK, filename, sha

for key in ("OMP_NUM_THREADS", "MKL_NUM_THREADS", "OPENBLAS_NUM_THREADS", "NUMEXPR_NUM_THREADS"):
    os.environ[key] = "1"

import numpy as np  # noqa: E402 - BLAS settings precede NumPy

REPORT = "extra-v1.json"
ROWS = "extra-v1.csv"
PORTRA = ASSETS / "reference-v1.bin"
NON_NEURAL = ("parent", "zero", "classic_raw")
BASELINES = (*NON_NEURAL, "portra_net")
METHODS = (*BASELINES, "stock_net")
SHAPES = {
    "mu": (75,), "sd": (75,), "scale": (9,),
    "0.weight": (64, 75), "0.bias": (64,),
    "2.weight": (32, 64), "2.bias": (32,),
    "4.weight": (9, 32), "4.bias": (9,),
}


def unpack(raw):
    if len(raw) != 29608 or raw[:4] != b"SPN1":
        raise ValueError("Bad SPN1 length or magic")
    if zlib.crc32(raw[:-4]) != int.from_bytes(raw[-4:], "big"):
        raise ValueError("Bad SPN1 CRC32")
    values = np.frombuffer(raw, dtype=">f4", count=7400, offset=4).astype(np.float32)
    if not np.isfinite(values).all() or (values[75:159] <= 0).any():
        raise ValueError("Invalid SPN1 values")
    offset, weights = 0, {}
    for name, shape in SHAPES.items():
        end = offset + int(np.prod(shape))
        weights[name] = values[offset:end].reshape(shape)
        offset = end
    if offset != len(values):
        raise ValueError("Unexpected layout")
    return weights


def fingerprint(path):
    raw = path.read_bytes()
    unpack(raw)
    return {"file": path.name, "bytes": len(raw), "crc32": raw[-4:].hex(),
            "sha256": hashlib.sha256(raw).hexdigest()}


def verify_assets():
    report = json.loads((HERE / REPORT).read_text(encoding="utf-8"))
    # Hash text in the same LF representation as the writer, even on a CRLF checkout.
    rows = (HERE / ROWS).read_text(encoding="utf-8")
    if (hashlib.sha256(rows.encode()).hexdigest() != report["rows_sha256"]
            or report["engine_sha256"] != ENGINE_SHA or fingerprint(PORTRA) != report["portra"]):
        raise ValueError("Report, engine or Portra control changed")
    for film in FILMS:
        info = fingerprint(ASSETS / filename(film))
        record = report["films"][film]
        if info != record["asset"] or record["paper"] != PAPER or record["scanFilm"] is not False:
            raise ValueError(f"Wrong weights or material for {film}")
        for split, count in [(2, 24), (3, 128)]:
            data = [r for r in csv.DictReader(rows.splitlines())
                    if r["film"] == film and int(r["split"]) == split]
            if [int(r["style_index"]) for r in data] != list(range(count)):
                raise ValueError("Incomplete style list")
            stats = summarize([[float(r[m]) for m in METHODS] for r in data])
            if any(record[f"split{split}"][key] != value for key, value in stats.items()):
                raise ValueError("Inconsistent per-style scores and summary")
        print(film, info)


def serial_forward(features, w):
    # ReferenceNet accumulates each row from the bias, one float at a time.
    # This is a host arithmetic check, not an Android execution.
    h = ((features - w["mu"]) / w["sd"]).clip(-5, 5)
    for layer in ("0", "2", "4"):
        terms = np.column_stack((w[layer + ".bias"], w[layer + ".weight"] * h))
        h = np.add.accumulate(terms, axis=1, dtype=np.float32)[:, -1]
        if layer != "4":
            h = np.maximum(h, 0)
    limits = np.array([1.7] * 6 + [.36, .23, 1.5])
    return (h * w["scale"]).astype(np.float64).clip(-limits, limits)


def remember(styles, scenes, p, x):
    # Compare every style and all six source clouds, not individual RGB values.
    style = p.tobytes()
    if style in styles:
        raise ValueError("Repeated style")
    styles.add(style)
    for scene in x:
        digest = hashlib.sha256(scene).digest()
        if digest in scenes:
            raise ValueError("Repeated scene")
        scenes.add(digest)


def summarize(rows):
    errors = np.asarray(rows, dtype=np.float64)
    if not np.isfinite(errors).all():
        raise ValueError("Non-finite probe errors")
    net = errors[:, -1]
    draws = np.random.default_rng(2026121501).integers(len(net), size=(10000, len(net)))
    summary = {"styles": len(net)}
    for name, values in zip(METHODS, errors.T):
        stats = {"mean": values.mean(), "median": np.median(values),
                 "p95": np.quantile(values, .95), "max": values.max()}
        if name in BASELINES:
            gain = values - net
            stats["stock_net_wins"] = int((gain > 0).sum())
            stats["gain_mean"] = gain.mean()
            stats["gain_ci95"] = np.quantile(gain[draws].mean(1), [.025, .975]).tolist()
        summary[name] = stats
    return summary


def training_record(folder, learn, model):
    log = (folder / "train.log").read_text(encoding="utf-8")
    match = re.search(r"torch (\S+) params 7241 seed 1472 chosen (\d+) val MSE (\S+) .*?"
                      r"max pytorch-numpy (\S+)", log)
    if not match:
        raise ValueError("Missing v1 training result")
    torch, epoch, mse, delta = match.groups()
    # Recompute training-only statistics rather than trusting the checkpoint file.
    _, features = learn.read(0)
    np.testing.assert_array_equal(model["mu"], features.mean((0, 1)))
    np.testing.assert_array_equal(model["sd"], features.std((0, 1)).clip(1e-5))
    return {
        "torch": torch,
        "numpy": np.__version__,
        "epoch": int(epoch),
        "validation_mse": float(mse),
        "max_torch_numpy_delta": float(delta),
        "split_sha256": [sha(folder / f"split{i}.npz") for i in range(3)],
        "checkpoint_sha256": sha(folder / "model.npz"),
    }


def evaluate(folder):
    # Spawned once per material: never reuse another stock's bench module/DLL.
    sys.path.insert(0, str(folder))
    import bench
    import learn
    import synth

    film = folder.name
    bridge = (folder / "bridge.cpp").read_text(encoding="utf-8")
    if bench.D != folder or f'p.film_stock = "{film}";' not in bridge:
        raise ValueError("Stock bridge mismatch")
    path = folder / filename(film)
    model = unpack(path.read_bytes())
    control = unpack(PORTRA.read_bytes())
    with np.load(folder / "model.npz", allow_pickle=False) as checkpoint:
        for key in SHAPES:
            np.testing.assert_array_equal(model[key], checkpoint[key])
    np.testing.assert_array_equal(model["scale"], synth.SCALE)
    if np.array_equal(model["0.weight"], control["0.weight"]):
        raise ValueError("Portra weights reused")
    styles, scenes = set(), set()
    for split, count in enumerate(synth.SIZES[:2]):
        with np.load(folder / f"split{split}.npz", allow_pickle=False) as data:
            if data["p"].shape != (count, 9):
                raise ValueError("Unexpected split size")
            for p, x in zip(data["p"], data["source"], strict=True):
                remember(styles, scenes, p, x)
    with np.load(folder / "joint.npz", allow_pickle=False) as data:
        joint = dict(data)

    # Same opaque raster as StockLabRenderTest's original single-image fixture.
    i = np.arange(512)
    rgb = np.column_stack((41*i+13, i*i*13+7*i+21, i*31+i//7)).astype(np.uint8)
    feat = learn.features(rgb)
    golden = serial_forward(feat, model)
    np.testing.assert_allclose(golden, learn.forward(feat, model), rtol=0, atol=1e-5)
    result = {
        "asset": fingerprint(path), "paper": PAPER, "scanFilm": False,
        "training": training_record(folder, learn, model),
        "host_fixture": golden.tolist(), "joint_sha256": sha(folder / "joint.npz"),
    }
    # Split 2 follows learn.deliver exactly. Split 3 has new style, scene and
    # random-probe streams; the neutral probes use half-step grey levels.
    extra = np.vstack((np.random.default_rng(20261215).random((512, 3)),
                       np.repeat(((np.arange(64)+.5)/64)[:, None], 3, axis=1))).astype(bench.F)
    outputs = []
    for split, count, probes in [(2, 24, bench.probes()), (3, 128, extra)]:
        parent = bench.render(None, probes)
        zero = bench.render(np.zeros(9, bench.F), probes)
        rows, forward_max = [], 0.0
        for idx in range(count):
            params, clouds = synth.group(split, idx)
            remember(styles, scenes, params, clouds)
            target = bench.render(params, clouds[0])
            codes = learn.u8(target)
            features = learn.features(codes)
            classic = learn.p_classic(learn.classic(codes))
            net = learn.forward(features, model)
            forward_max = max(forward_max, float(abs(serial_forward(features, model) - net).max()))
            if split == 2:
                for name, value in [("p_true", params), ("source", clouds[0]), ("target", target),
                                    ("p_net", net), ("p_classic_raw", classic)]:
                    np.testing.assert_array_equal(value, joint[name][idx])
            truth = bench.render(params, probes)
            predictions = [parent, zero, bench.render(classic, probes),
                           bench.render(learn.forward(features, control), probes),
                           bench.render(net, probes)]
            errors = [float(np.abs(y - truth).mean() * 255) for y in predictions]
            rows.append(errors)
            outputs.append([film, split, idx, *errors])
        summary = summarize(rows)
        summary["max_serial_delta"] = forward_max
        result[f"split{split}"] = summary
        print(film, split, {key: round(float(summary[key]["mean"]), 5) for key in METHODS}, flush=True)
        if forward_max > 1e-5:
            raise ValueError("Host forward arithmetic mismatch")
        if not all(summary["stock_net"]["mean"] < summary[key]["mean"] for key in NON_NEURAL):
            raise ValueError(f"{film}: no average gain over all three non-neural baselines")
    if len(styles) != 728 or len(scenes) != 4368:
        raise ValueError("Unexpected style/scene coverage")
    return result, outputs


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("run", nargs="?", help="spn1-* directory name printed by train_extra.py")
    parser.add_argument("--check", action="store_true", help="Compare rerun to assets and reports")
    args = parser.parse_args()
    if sha(ASSETS / "engine.bin") != ENGINE_SHA:
        raise ValueError("Unexpected engine.bin")
    if not args.run or args.check:
        verify_assets()
    if not args.run:
        return
    run = (WORK / args.run).resolve(strict=True)
    if run.parent != WORK.resolve() or not run.name.startswith("spn1-"):
        raise ValueError("Expected an isolated train_extra run")
    folders = [run / film for film in FILMS]
    candidates = [(folder / filename(folder.name)).read_bytes() for folder in folders]
    if len(set(candidates)) != len(FILMS):
        raise ValueError("Duplicated stock weights")
    if args.check:
        for film, raw in zip(FILMS, candidates):
            if raw != (ASSETS / filename(film)).read_bytes():
                raise ValueError(f"Retraining differs: {film}")
    with mp.get_context("spawn").Pool(len(FILMS), maxtasksperchild=1) as workers:
        results = workers.map(evaluate, folders, chunksize=1)
    out = Path(tempfile.mkdtemp(prefix="eval-", dir=run))
    with (out / ROWS).open("x", newline="", encoding="utf-8") as dst:
        writer = csv.writer(dst, lineterminator="\n")
        writer.writerow(["film", "split", "style_index", *METHODS])
        for _, outputs in results:
            writer.writerows(outputs)
    summary = {"engine_sha256": ENGINE_SHA, "rows_sha256": sha(out / ROWS),
               "portra": fingerprint(PORTRA), "metric": "synthetic single-scene probe sRGB MAE * 255",
               "films": {film: result for film, (result, _) in zip(FILMS, results)}}
    with (out / REPORT).open("x", encoding="utf-8", newline="\n") as dst:
        json.dump(summary, dst, indent=2, allow_nan=False)
        dst.write("\n")
    print("Results:", out)
    if args.check:
        for name in (ROWS, REPORT):
            if (out / name).read_text(encoding="utf-8") != (HERE / name).read_text(encoding="utf-8"):
                raise ValueError(f"Rerun differs: {name}")
        print("Both SPN1 files and all synthetic scores reproduced")


if __name__ == "__main__":
    main()
