"""Optional, bounded chromatic refinement. These are *metameric* spectra, not measurements."""

from dataclasses import dataclass
import hashlib
from pathlib import Path
import subprocess

import numpy as np

ENGINE = Path(__file__).resolve().parents[2] / 'engine/src/main/assets/engine/engine.bin'
ENGINE_HASH = '793208861abbf022e02f2fb09e7b3a5a36a41a1e7f379b0dadd46f4d7a26a46d'
Y = np.array([.2126, .7152, .0722], dtype=np.float32)


def native(checker, mode, path, pixels=None):
    return subprocess.check_output([checker, mode, path], input=pixels,
                                   creationflags=getattr(subprocess, 'CREATE_NO_WINDOW', 0))


def load_basis(checker):
    # The native asset reader is for our baked asset only, not untrusted model files.
    if hashlib.sha256(ENGINE.read_bytes()).hexdigest() != ENGINE_HASH:
        raise ValueError('Unverified engine.bin; check the spectral basis before use')
    raw = native(checker, '--basis', ENGINE)
    wave = np.frombuffer(raw, '<f4').reshape(81, 4)
    if not np.array_equal(wave[:, 0], np.arange(380, 781, 5)) or not np.isfinite(wave).all():
        raise ValueError('Invalid wavelength axis or basis')
    return wave[:, 1:].copy()


def decode(code):
    v = np.clip(code, 0., 1.)
    return np.where(v <= .04045, v / 12.92, ((v + .055) / 1.055) ** 2.4)


def encode(rgb):
    v = np.clip(rgb, 0., 1.)
    return np.where(v <= .0031308, v * 12.92, 1.055 * v ** (1. / 2.4) - .055)


def probes(code):
    # Fixed positions, independent of the optimizer and of the requested LUT size.
    h, w, _ = code.shape
    stride = max(1, int(np.ceil(np.sqrt(h * w / 32768))))
    return decode(code[::stride, ::stride].reshape(-1, 3))


def zones(rgb):
    """Continuous counterpart of ReferenceAnalysis.image: sort by luma bin, not by pixel."""
    y = rgb @ Y
    keep = (y >= .001) & (y <= .995)
    n = int(keep.sum())
    if not n or n < len(rgb) // 200:
        raise ValueError('Insufficient unclipped pixels to estimate a palette')
    a = rgb[keep]
    bins = (np.sqrt(y[keep]) * 255).astype(int)
    hist = np.bincount(bins, minlength=256)
    rank = (hist.cumsum() - .5 * hist) / n
    votes = np.maximum(0, 1 - abs(3 * rank[:, None] - [.5, 1.5, 2.5])) + .04
    peak = a.max(axis=1) + .015
    sat = (a.max(axis=1) - a.min(axis=1)) / peak
    weights = 1 / ((1 + 3 * sat ** 2) * peak)
    sums = np.stack([np.bincount(bins, channel * weights, minlength=256) for channel in a.T], axis=1)
    colors = votes.T @ sums
    return (colors / colors.max(axis=1, keepdims=True)).astype(np.float32)


def spectra(colors, basis):
    # spk::reference::estimate: 3 RGB coefficients, 81 Mallett samples, unit peak per zone.
    s = colors @ basis.T
    return np.clip(s / s.max(axis=1, keepdims=True), 0, 1)


@dataclass
class Correction:
    knots: np.ndarray
    gains: np.ndarray  # per-zone R/G and B/G log gains; the luminance is preserved separately

    def apply_linear(self, rgb):
        y = rgb @ Y
        x = np.sqrt(y)
        shifted = rgb.copy()
        for i, channel in enumerate((0, 2)):
            shifted[..., channel] *= np.exp(np.interp(x, self.knots, self.gains[:, i]))
        shifted *= (y / np.maximum(shifted @ Y, 1e-12))[..., None]
        # Shorten the colour move, rather than clipping individual highlight channels.
        delta = shifted - rgb
        headroom = np.where(delta > 0, (1 - rgb) / np.maximum(delta, 1e-12), 1.)
        return rgb + delta * np.minimum(headroom.min(axis=-1), 1.)[..., None]

    def apply(self, code):
        return encode(self.apply_linear(decode(code)))


def refine(code, target, basis):
    """Fit 6 color parameters on a proxy, never match scene brightness/geometry.

    Fixed tone knots keep the correction a function of RGB, so it can be baked.
    Ridge + adjacent-zone penalties and a hard box limit scene-driven colour casts.
    """
    rgb = probes(code)
    x = np.sqrt(rgb @ Y)
    knots = np.quantile(x, [1/6, 1/2, 5/6])
    if np.min(np.diff(knots)) < .025:
        return None, 'Not enough tonal separation; kept the neural result'

    def residual(p):
        g = p.reshape(3, 2)
        corrected = Correction(knots, g).apply_linear(rgb)
        diff = spectra(zones(corrected), basis) - target
        return np.concatenate([diff.ravel() / 9, .28 * p, .18 * np.diff(g, axis=0).ravel()])

    p = np.zeros(6)
    err = residual(p)
    start = err @ err
    for _ in range(3):
        step = .003
        jac = np.stack([(residual(p + d) - err) / step for d in np.eye(6) * step], axis=1)
        update = np.linalg.lstsq(jac, -err, rcond=None)[0]
        for scale in (1, .5, .25):
            candidate = np.clip(p + update * scale, -.14, .14)
            other = residual(candidate)
            if other @ other < err @ err - 1e-8:
                p, err = candidate, other
                break
        else:
            break
    if start - err @ err <= 1e-8:
        return None, 'No proxy gain; kept the neural result'
    return Correction(knots, p.reshape(3, 2)), None
