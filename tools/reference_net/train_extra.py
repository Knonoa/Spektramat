"""Rebuild two SPN1 initializers in a fresh, isolated Windows host workspace."""

import hashlib
import os
import subprocess
import sys
import tempfile
from pathlib import Path

HERE = Path(__file__).resolve().parent
ROOT = HERE.parents[1]
WORK = ROOT / "build/next/training"
ASSETS = ROOT / "engine/src/main/assets/engine"
FILMS = ("kodak_ektar_100", "kodak_gold_200")
PAPER = "kodak_portra_endura"
ENGINE_SHA = "793208861abbf022e02f2fb09e7b3a5a36a41a1e7f379b0dadd46f4d7a26a46d"
TEMPLATES = ("compile.ps1", "bridge.cpp", "bench.py", "synth.py", "learn.py", "export.py")
TEMPLATE_SHA = "01568ab08ba16b6d1b9bf735e6258fd144d501f3c44224b691a79ce9a150949a"


def filename(film):
    return f"reference-{film}-v1.bin"


def sha(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()


# Adapt only the copies. Both the parent and every derived profile must go
# through the chosen stock's declared print path, not RenderParams' Portra 400.
MATERIAL = r'''
static spk::RenderParams material() {
    spk::RenderParams p;
    p.film_stock = "@FILM@";
    return p;
}
'''
PREFLIGHT = r'''
    const auto p = material();
    const auto* f = ctx.data.film(p.film_stock);
    const auto* paper = ctx.data.paper(p.print_stock);
    if (!f || f->positive || f->bw || f->cine || p.scan_film != f->positive ||
        !paper || paper->bw || paper->cine || p.print_stock != "@PAPER@" ||
        f->target_print != p.print_stock) throw std::string("unexpected stock/print/scan");
    float cmy[3];
    if (p.scanner_full_white_extension || p.scanner_black_correction || p.scanner_white_correction ||
        p.enlarger_illuminant != "TH-KG3" || !p.neutral_filters_from_database ||
        !ctx.data.neutral_filter(p.print_stock, p.enlarger_illuminant, p.film_stock, cmy))
        throw std::string("unexpected scanner or neutral filter");
    std::printf("%s / %s scan=%d TH-KG3 CMY=%.8g,%.8g,%.8g\n", f->stock.c_str(),
                f->target_print.c_str(), int(p.scan_film), cmy[0], cmy[1], cmy[2]);
'''


def stage(directory, film):
    directory.mkdir(exist_ok=False)

    def copy(name, *changes):
        text = (HERE / name).read_text(encoding="utf-8")
        for before, after in changes:
            if text.count(before) != 1:
                raise ValueError(f"Unexpected v1 source fragment in {name}: {before!r}")
            text = text.replace(before, after)
        with (directory / name).open("x", encoding="utf-8", newline="\n") as dst:
            dst.write(text)

    copy(
        "compile.ps1",
        ("$project = Split-Path -Parent (Split-Path -Parent $PSScriptRoot)",
         "$project = $env:SPN_PROJECT"),
    )
    copy(
        "bridge.cpp",
        ("API start(", MATERIAL.replace("@FILM@", film) + "API start("),
        ('    spk::RenderParams p;\n    if(p.film_stock!="kodak_portra_400" || '
         'p.print_stock!="kodak_portra_endura" || p.scan_film) return 3;',
         PREFLIGHT.replace("@PAPER@", PAPER)),
        ("spk::RenderParams rp;", "auto rp = material();"),
    )
    level = len(directory.relative_to(ROOT).parts) - 1
    copy("bench.py", ("D.parents[1]", f"D.parents[{level}]"))
    copy("synth.py")
    copy("learn.py")
    copy(
        "export.py",
        ('root / "engine/src/main/assets/engine/reference-v1.bin"',
         f'Path(__file__).with_name("{filename(film)}")'),
    )


def train(directory, film):
    stage(directory, film)
    env = dict(os.environ, SPN_PROJECT=str(ROOT), PYTHONIOENCODING="utf-8", TEMP=str(directory), TMP=str(directory))
    python = [sys.executable, "-B", "-u"]
    commands = [
        (["pwsh.exe", "-NoProfile", "-File", "compile.ps1"], ["bridge.dll"]),
        ([*python, "synth.py"], [f"split{i}.npz" for i in range(3)]),
        ([*python, "learn.py"], ["model.npz", "joint.npz", "joint.tmp.npz"]),
        ([*python, "export.py"], [filename(film)]),
        ([*python, "export.py", "--check"], []),
    ]
    with (directory / "train.log").open("x", encoding="utf-8", newline="\n") as log:
        for command, new_files in commands:
            for name in new_files:
                if (directory / name).exists():
                    raise FileExistsError(directory / name)
            result = subprocess.run(
                command, cwd=directory, env=env, stdout=subprocess.PIPE, stderr=subprocess.STDOUT,
                text=True, encoding="utf-8", errors="replace",
            )
            print(result.stdout, file=log, end="", flush=True)
            print(result.stdout, end="", flush=True)
            result.check_returncode()
    print(film, "SPN1 SHA256", sha(directory / filename(film)), flush=True)


def main():
    sys.stdout.reconfigure(errors="backslashreplace")
    if len(sys.argv) != 1:
        raise SystemExit("Usage: python -B tools/reference_net/train_extra.py")
    if sha(ASSETS / "engine.bin") != ENGINE_SHA:
        raise ValueError("Expected the v1 training engine.bin")
    # Hash the originals as LF text, independent of the checkout's line endings.
    sources = "".join((HERE / name).read_text(encoding="utf-8") for name in TEMPLATES)
    if hashlib.sha256(sources.encode()).hexdigest() != TEMPLATE_SHA:
        raise ValueError("Review changes to the six v1 templates before retraining")
    WORK.mkdir(parents=True, exist_ok=True)
    run = Path(tempfile.mkdtemp(prefix="spn1-", dir=WORK))
    print("Run:", run, flush=True)
    for film in FILMS:
        train(run / film, film)
    print("Next: python -B tools/reference_net/evaluate_extra.py", run.name)


if __name__ == "__main__":
    main()
