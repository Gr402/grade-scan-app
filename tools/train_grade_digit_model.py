#!/usr/bin/env python3
"""Train the small local grade-digit classifier used by GradeScan (phase 2).

This is a *synthetic feasibility baseline*, not a teacher-handwriting model.  It renders
0-9 with locally installed fonts, applies geometric/stroke augmentation, converts glyphs
to binary masks and normalises them exactly like the Kotlin runtime (24 px tight box inside
a 32x32 canvas, bilinear sampling).  Only the resulting numeric weights are shipped; fonts,
rendered images and datasets are never committed or sent anywhere.

Requirements: Python 3.10+, numpy, Pillow.  No network access is used.
Example:
  python tools/train_grade_digit_model.py --fonts-dir C:/Windows/Fonts --out .tmp/grade-model
The output model.bin is a custom little-endian format consumed by DigitClassifier.kt.
"""
from __future__ import annotations

import argparse
import hashlib
import json
import math
import os
import sys
import time
from pathlib import Path

import numpy as np
from PIL import Image, ImageDraw, ImageFilter, ImageFont

CANVAS = 32
INNER = 24.0
MAGIC = b"GSMLP1\0\0"

# Handwriting-like, casual and a few print fonts.  Fonts are only used locally to synthesise
# examples; proprietary font files are not copied into the repository or APK.
ALL_FONTS = [
    "Inkfree.ttf", "segoepr.ttf", "segoeprb.ttf", "segoesc.ttf", "segoescb.ttf",
    "LHANDW.TTF", "BRADHITC.TTF", "FREESCPT.TTF", "FRSCRIPT.TTF", "Gabriola.ttf",
    "comici.ttf", "comicbd.ttf", "comic.ttf", "MISTRAL.TTF", "mvboli.ttf", "MSYI.TTF",
    "ITCEDSCR.TTF", "KUNSTLER.TTF", "segoeuii.ttf", "calibrii.ttf", "Candara.ttf",
    "SCRIPTBL.TTF", "PRISTINA.TTF", "VINERITC.TTF", "STXINWEI.TTF", "segoeuib.ttf",
    "ariali.ttf", "georgiai.ttf", "timesi.ttf", "calibriz.ttf",
]
# Entire font families withheld during the generalisation check.  They are added back for
# the final exported weights; real teacher red-pen accuracy still requires a real benchmark.
HOLDOUT_FONTS = ["Inkfree.ttf", "segoepr.ttf", "BRADHITC.TTF", "mvboli.ttf", "Gabriola.ttf", "comici.ttf"]


def tight_crop(mask: np.ndarray) -> np.ndarray:
    ys, xs = np.nonzero(mask)
    if len(xs) == 0:
        return mask
    return mask[ys.min():ys.max() + 1, xs.min():xs.max() + 1]


def normalize_mask(mask: np.ndarray) -> np.ndarray:
    """Same geometry as DigitClassifier.normalizeGlyph: binary mask -> 32x32 [0,1]."""
    crop = tight_crop(mask).astype(np.float32)
    gh, gw = crop.shape
    if gh == 0 or gw == 0:
        return np.zeros((CANVAS, CANVAS), dtype=np.float32)
    scale = INNER / max(gh, gw)
    drawn_h, drawn_w = gh * scale, gw * scale
    off_x, off_y = (CANVAS - drawn_w) / 2.0, (CANVAS - drawn_h) / 2.0
    ty, tx = np.mgrid[0:CANVAS, 0:CANVAS].astype(np.float32)
    sx = (tx + 0.5 - off_x) / scale - 0.5
    sy = (ty + 0.5 - off_y) / scale - 0.5
    x0 = np.floor(sx).astype(np.int32)
    y0 = np.floor(sy).astype(np.int32)
    fx = (sx - x0).astype(np.float32)
    fy = (sy - y0).astype(np.float32)
    padded = np.pad(crop, ((1, 1), (1, 1)), mode="constant")

    def at(yy: np.ndarray, xx: np.ndarray) -> np.ndarray:
        ok = (xx >= 0) & (xx < gw) & (yy >= 0) & (yy < gh)
        vals = padded[np.clip(yy + 1, 0, gh + 1), np.clip(xx + 1, 0, gw + 1)]
        return np.where(ok, vals, 0.0)

    v00 = at(y0, x0)
    v10 = at(y0, x0 + 1)
    v01 = at(y0 + 1, x0)
    v11 = at(y0 + 1, x0 + 1)
    top = v00 * (1.0 - fx) + v10 * fx
    bot = v01 * (1.0 - fx) + v11 * fx
    return (top * (1.0 - fy) + bot * fy).astype(np.float32)


def dilate(mask: np.ndarray) -> np.ndarray:
    p = np.pad(mask, 1, mode="constant")
    out = np.zeros_like(mask)
    for dy in range(3):
        for dx in range(3):
            out |= p[dy:dy + mask.shape[0], dx:dx + mask.shape[1]]
    return out


def erode(mask: np.ndarray) -> np.ndarray:
    p = np.pad(mask, 1, mode="constant", constant_values=True)
    out = np.ones_like(mask)
    for dy in range(3):
        for dx in range(3):
            out &= p[dy:dy + mask.shape[0], dx:dx + mask.shape[1]]
    return out


def base_render(font_path: str, digit: int, size: int) -> Image.Image:
    font = ImageFont.truetype(font_path, size)
    side = size * 3
    image = Image.new("L", (side, side), 0)
    ImageDraw.Draw(image).text((size // 2, size // 2), str(digit), fill=255, font=font)
    return Image.fromarray(tight_crop(np.asarray(image)))


def elastic_warp(gray: np.ndarray, rng: np.random.Generator) -> np.ndarray:
    h, w = gray.shape
    amp = rng.uniform(0.025, 0.085) * max(h, w)
    period = max(h, w) * rng.uniform(0.65, 1.7)
    yy, xx = np.mgrid[0:h, 0:w].astype(np.float32)
    phase_x, phase_y = rng.uniform(0, 2 * math.pi, size=2)
    dx = amp * np.sin(2 * math.pi * yy / period + phase_x) * np.cos(math.pi * xx / w + phase_y * 0.3)
    dy = amp * np.sin(2 * math.pi * xx / period + phase_y) * np.cos(math.pi * yy / h + phase_x * 0.3)
    sx, sy = xx + dx, yy + dy
    x0, y0 = np.floor(sx).astype(np.int32), np.floor(sy).astype(np.int32)
    fx, fy = sx - x0, sy - y0
    pad = np.pad(gray.astype(np.float32), 1, mode="constant")
    def at(ax: np.ndarray, ay: np.ndarray) -> np.ndarray:
        ok = (ax >= 0) & (ax < w) & (ay >= 0) & (ay < h)
        vals = pad[np.clip(ay + 1, 0, h + 1), np.clip(ax + 1, 0, w + 1)]
        return np.where(ok, vals, 0.0)
    out = ((1 - fy) * ((1 - fx) * at(x0, y0) + fx * at(x0 + 1, y0))
           + fy * ((1 - fx) * at(x0, y0 + 1) + fx * at(x0 + 1, y0 + 1)))
    return out


def augment(base: Image.Image, rng: np.random.Generator, font_name: str) -> np.ndarray:
    w, h = base.size
    side = int(max(w, h) * 1.45) + 16
    canvas = Image.new("L", (side, side), 0)
    canvas.paste(base, ((side - w) // 2, (side - h) // 2))
    angle = math.radians(rng.uniform(-15.0, 15.0))
    shear = rng.uniform(-0.23, 0.23)
    sx = rng.uniform(0.78, 1.22)
    sy = rng.uniform(0.86, 1.14)
    forward = np.array([[math.cos(angle), -math.sin(angle)], [math.sin(angle), math.cos(angle)]]) @ np.array([[sx, shear], [0.0, sy]])
    inv = np.linalg.inv(forward)
    c = side / 2.0
    c0 = c - (inv[0, 0] * c + inv[0, 1] * c)
    c1 = c - (inv[1, 0] * c + inv[1, 1] * c)
    coeff = (inv[0, 0], inv[0, 1], c0, inv[1, 0], inv[1, 1], c1)
    warped = canvas.transform((side, side), Image.Transform.AFFINE, coeff, resample=Image.Resampling.BICUBIC)
    gray = np.asarray(warped).astype(np.float32)
    if rng.random() < 0.78:
        gray = elastic_warp(gray, rng)
    mask = gray > rng.uniform(95.0, 165.0)
    # Pen-pressure / stroke-weight variation at source resolution.
    n_dilate = int(rng.choice([0, 1, 2, 2, 3], p=[0.16, 0.26, 0.34, 0.14, 0.10]))
    n_erode = int(rng.choice([0, 1], p=[0.82, 0.18]))
    for _ in range(n_dilate):
        mask = dilate(mask)
    for _ in range(n_erode):
        mask = erode(mask)
    if rng.random() < 0.20:
        mask = mask ^ ((rng.random(mask.shape) < rng.uniform(0.004, 0.018)) & mask)
    mask = tight_crop(mask)
    if mask.shape[0] < 8 or mask.shape[1] < 3:
        return np.zeros((CANVAS, CANVAS), dtype=np.float32)
    out = normalize_mask(mask)
    if rng.random() < 0.5:
        # Small sub-cell jitter of the already centred glyph, mimicking bbox quantisation.
        dx, dy = rng.integers(-1, 2, size=2)
        if dx or dy:
            out = np.roll(np.roll(out, int(dy), axis=0), int(dx), axis=1)
    return out


def make_dataset(fonts: list[str], fonts_dir: str, per_class_font: int, seed: int):
    rng = np.random.default_rng(seed)
    images, labels = [], []
    valid_fonts = []
    for name in fonts:
        path = os.path.join(fonts_dir, name)
        bases = {}
        ok = True
        for digit in range(10):
            try:
                bases[digit] = [base_render(path, digit, s) for s in (170, 205, 240)]
            except Exception as exc:  # missing/broken font: skip whole font
                print(f"skip font {name}: {exc}")
                ok = False
                break
        if not ok:
            continue
        valid_fonts.append(name)
        for digit in range(10):
            for i in range(per_class_font):
                base = bases[digit][int(rng.integers(0, len(bases[digit])))]
                images.append(augment(base, rng, name))
                labels.append(digit)
        print(f"  generated {name} total={len(labels)}", flush=True)
    X = np.stack(images).astype(np.float32).reshape(len(images), -1)
    y = np.asarray(labels, dtype=np.int64)
    return X, y, valid_fonts


def init_params(rng: np.random.Generator, dims=(1024, 96, 48, 10)):
    shapes = [(dims[i], dims[i + 1]) for i in range(len(dims) - 1)]
    ws, bs = [], []
    for fi, fo in shapes:
        ws.append((rng.standard_normal((fi, fo)) * math.sqrt(2.0 / fi)).astype(np.float32))
        bs.append(np.zeros(fo, dtype=np.float32))
    return ws, bs


def train_numpy(X: np.ndarray, y: np.ndarray, epochs: int, batch: int = 128, lr: float = 0.0012,
                seed: int = 7, dropout: float = 0.12, label_smoothing: float = 0.04,
                verbose_every: int = 1, X_val: np.ndarray | None = None, y_val: np.ndarray | None = None):
    rng = np.random.default_rng(seed)
    N, D = X.shape
    ws, bs = init_params(rng)
    params = ws + bs
    ms = [np.zeros_like(p) for p in params]
    vs = [np.zeros_like(p) for p in params]
    beta1, beta2, eps, wd = 0.9, 0.999, 1e-8, 1e-5
    step = 0
    for epoch in range(1, epochs + 1):
        perm = rng.permutation(N)
        started = time.time()
        total_loss = 0.0
        # cosine decay to 8% of peak
        cur_lr = lr * (0.08 + 0.92 * 0.5 * (1 + math.cos(math.pi * (epoch - 1) / epochs)))
        for start in range(0, N, batch):
            idx = perm[start:start + batch]
            xb, yb = X[idx], y[idx]
            b = len(idx)
            # forward
            z1 = xb @ ws[0] + bs[0]
            a1 = np.maximum(z1, 0.0)
            drop_mask = (rng.random(a1.shape) >= dropout).astype(np.float32) / (1.0 - dropout)
            a1d = a1 * drop_mask
            z2 = a1d @ ws[1] + bs[1]
            a2 = np.maximum(z2, 0.0)
            logits = a2 @ ws[2] + bs[2]
            logits = logits - logits.max(axis=1, keepdims=True)
            exp = np.exp(logits)
            probs = exp / exp.sum(axis=1, keepdims=True)
            target = np.full((b, 10), label_smoothing / 10.0, dtype=np.float32)
            target[np.arange(b), yb] += 1.0 - label_smoothing
            total_loss += float(-np.log(np.maximum(probs[np.arange(b), yb], 1e-9)).mean())
            # backward
            g_logits = (probs - target) / b
            gW3 = a2.T @ g_logits + wd * ws[2]
            gb3 = g_logits.sum(axis=0)
            g_a2 = g_logits @ ws[2].T
            g_z2 = g_a2 * (z2 > 0.0)
            gW2 = a1d.T @ g_z2 + wd * ws[1]
            gb2 = g_z2.sum(axis=0)
            g_a1d = g_z2 @ ws[1].T
            g_a1 = g_a1d * drop_mask
            g_z1 = g_a1 * (z1 > 0.0)
            gW1 = xb.T @ g_z1 + wd * ws[0]
            gb1 = g_z1.sum(axis=0)
            grads = [gW1, gW2, gW3, gb1, gb2, gb3]
            step += 1
            bc1 = 1 - beta1 ** step
            bc2 = 1 - beta2 ** step
            for i, (p, g) in enumerate(zip(params, grads)):
                ms[i] = beta1 * ms[i] + (1 - beta1) * g
                vs[i] = beta2 * vs[i] + (1 - beta2) * (g * g)
                mhat = ms[i] / bc1
                vhat = vs[i] / bc2
                p -= cur_lr * mhat / (np.sqrt(vhat) + eps)
        subset = min(N, 8000)
        train_acc = float((predict(ws, bs, X[:subset]).argmax(axis=1) == y[:subset]).mean())
        msg = f"epoch {epoch:02d}/{epochs} loss={total_loss / (N / batch):.4f} train_acc={train_acc:.4f} lr={cur_lr:.5f} {time.time()-started:.1f}s"
        if X_val is not None:
            msg += f" heldout_style_acc={accuracy(ws, bs, X_val, y_val):.4f}"
        if verbose_every > 0 and (epoch % verbose_every == 0 or epoch == 1 or epoch == epochs):
            print(msg, flush=True)
    return ws, bs


def predict(ws, bs, X: np.ndarray, batch: int = 512) -> np.ndarray:
    outs = []
    for start in range(0, len(X), batch):
        xb = X[start:start + batch]
        a = np.maximum(xb @ ws[0] + bs[0], 0)
        a = np.maximum(a @ ws[1] + bs[1], 0)
        outs.append(a @ ws[2] + bs[2])
    return np.concatenate(outs)


def accuracy(ws, bs, X, y=None, batch: int = 512) -> float:
    pred = np.concatenate([predict(ws, bs, X[i:i + batch]).argmax(axis=1) for i in range(0, len(X), batch)])
    if y is None:
        # training accuracy helper is only used with labels stored separately in caller
        return float("nan")
    return float((pred == y).mean())


def export_model(path: Path, ws, bs, metadata: dict):
    path.parent.mkdir(parents=True, exist_ok=True)
    with path.open("wb") as f:
        f.write(MAGIC)
        for value in (1, 1024, 96, 48, 10):
            f.write(int(value).to_bytes(4, "little", signed=True))
        for arr in ws + bs:
            f.write(np.asarray(arr, dtype="<f4").tobytes())
    raw = path.read_bytes()
    metadata["artifact_sha256"] = hashlib.sha256(raw).hexdigest()
    metadata["artifact_bytes"] = len(raw)
    with path.with_suffix(".json").open("w", encoding="utf-8", newline="\n") as f:
        f.write(json.dumps(metadata, ensure_ascii=False, indent=2))
    print(f"exported {path} bytes={len(raw)} sha256={metadata['artifact_sha256']}")


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--fonts-dir", default="C:/Windows/Fonts")
    ap.add_argument("--out", default=".tmp/grade-model")
    ap.add_argument("--per-class-font", type=int, default=72)
    ap.add_argument("--epochs", type=int, default=24)
    ap.add_argument("--probe-epochs", type=int, default=14)
    ap.add_argument("--seed", type=int, default=20261226)
    ap.add_argument("--skip-probe", action="store_true")
    args = ap.parse_args()
    out = Path(args.out)
    out.mkdir(parents=True, exist_ok=True)
    available = [f for f in ALL_FONTS if os.path.exists(os.path.join(args.fonts_dir, f))]
    holdout = [f for f in HOLDOUT_FONTS if f in available]
    train_fonts = [f for f in available if f not in holdout]
    print(f"fonts available={len(available)} train_styles={len(train_fonts)} holdout_styles={holdout}", flush=True)

    npz_train = out / "train.npz"
    npz_hold = out / "holdout.npz"
    if npz_train.exists() and (out / "holdout.npz").exists():
        a = np.load(npz_train); Xtr, ytr = a["X"], a["y"]
        a = np.load(npz_hold); Xho, yho = a["X"], a["y"]
        print(f"reused dataset train={len(ytr)} holdout={len(yho)}", flush=True)
    else:
        t = time.time()
        Xtr, ytr, f1 = make_dataset(train_fonts, args.fonts_dir, args.per_class_font, args.seed)
        Xho, yho, f2 = make_dataset(holdout, args.fonts_dir, max(40, args.per_class_font // 2), args.seed + 1)
        np.savez_compressed(npz_train, X=Xtr, y=ytr)
        np.savez_compressed(npz_hold, X=Xho, y=yho)
        print(f"dataset generated in {time.time()-t:.1f}s train={Xtr.shape} holdout={Xho.shape}", flush=True)

    metadata = {"name": "grade-digits-mlp-v1", "kind": "GRADE_DIGIT_CLASSIFIER", "version": "1.0.0",
                "license": "project-local synthetic baseline; no third-party model weights",
                "input": "32x32 binary glyph coverage, 24px tight normalised box, bilinear",
                "architecture": "MLP 1024-96-48-10 ReLU", "seed": args.seed}
    if not args.skip_probe:
        print("--- provisional model: held-out font families ---", flush=True)
        ws_p, bs_p = train_numpy(Xtr, ytr, args.probe_epochs, seed=11, X_val=Xho, y_val=yho)
        logits = predict(ws_p, bs_p, Xho)
        pred = logits.argmax(axis=1)
        conf = np.exp(logits - logits.max(axis=1, keepdims=True)); conf /= conf.sum(axis=1, keepdims=True)
        top_conf = conf.max(axis=1)
        cm = np.zeros((10, 10), dtype=int)
        for t, p in zip(yho, pred):
            cm[int(t), int(p)] += 1
        metadata["heldout_fonts"] = holdout
        metadata["heldout_samples"] = int(len(yho))
        metadata["heldout_style_accuracy"] = float((pred == yho).mean())
        metadata["heldout_confusion"] = cm.tolist()
        metadata["heldout_confidence_mean_correct"] = float(top_conf[pred == yho].mean())
        metadata["heldout_confidence_mean_wrong"] = float(top_conf[pred != yho].mean()) if (pred != yho).any() else None
        print("heldout accuracy", metadata["heldout_style_accuracy"], "confusion:\n", cm, flush=True)
        (out / "probe-metrics.json").write_text(json.dumps(metadata, ensure_ascii=False, indent=2), encoding="utf-8")

    print("--- final model: all available font styles ---", flush=True)
    Xall = np.concatenate([Xtr, Xho], axis=0)
    yall = np.concatenate([ytr, yho], axis=0)
    ws, bs = train_numpy(Xall, yall, args.epochs, seed=23)
    logits = predict(ws, bs, Xall[:4000])
    train_sub_acc = float((logits.argmax(axis=1) == yall[:4000]).mean())
    metadata["train_subset_accuracy"] = train_sub_acc
    metadata["final_fonts"] = available
    metadata["samples_total"] = int(len(yall))
    metadata["epochs"] = args.epochs
    metadata["input_normalisation"] = {"canvas": CANVAS, "inner": INNER, "interpolation": "bilinear"}
    export_model(out / "model.bin", ws, bs, metadata)
    print("done", flush=True)


if __name__ == "__main__":
    main()
