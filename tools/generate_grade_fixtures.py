#!/usr/bin/env python3
"""Create synthetic red-pen score frames for end-to-end regression of GradeVision.

IMPORTANT: these are font-rendered synthetic images, NOT photographs of real teacher
handwriting. They contain no student data. The manifest intentionally stores only anonymous
fixture ids, generic expected values/modes and synthetic pen style labels.

Usage: python tools/generate_grade_fixtures.py --out app/src/test/resources/grade-fixtures
"""
from __future__ import annotations

import argparse
import json
import os
import random
from pathlib import Path

import numpy as np
from PIL import Image, ImageDraw, ImageFilter, ImageFont

W, H = 960, 1280
FONT_DIR = "C:/Windows/Fonts"
FONTS = [
    "Inkfree.ttf", "segoepr.ttf", "segoeprb.ttf", "segoesc.ttf", "LHANDW.TTF", "BRADHITC.TTF",
    "FREESCPT.TTF", "FRSCRIPT.TTF", "Gabriola.ttf", "comici.ttf", "comicbd.ttf", "MISTRAL.TTF",
    "mvboli.ttf", "MSYI.TTF", "ITCEDSCR.TTF", "KUNSTLER.TTF", "segoeuii.ttf", "calibrii.ttf",
    "Candara.ttf", "PRISTINA.TTF", "STXINWEI.TTF", "ariali.ttf", "georgiai.ttf", "timesi.ttf",
    "arial.ttf", "comic.ttf", "FREESCPT.TTF", "segoepr.ttf",
]
# name: typical RGB ink colour; actual values jitter around these each sample.
PENS = {
    "gel_red": (224, 36, 48),
    "crimson": (190, 28, 60),
    "dark_red": (142, 24, 34),
    "rose_red": (222, 64, 86),
    "orange_red": (226, 78, 42),
    "brick_red": (180, 48, 38),
    "magenta_red": (196, 34, 76),
}


def paper_background(rng: random.Random, warm: bool = True) -> np.ndarray:
    yy, xx = np.mgrid[0:H, 0:W].astype(np.float32)
    base = rng.uniform(224, 248) if warm else rng.uniform(217, 244)
    grad_x = rng.uniform(-14, 14) * (xx / W - 0.5)
    grad_y = rng.uniform(-18, 10) * (yy / H - 0.5)
    vignette = rng.uniform(4, 14) * (((xx - W / 2) / (W / 2)) ** 2 + ((yy - H / 2) / (H / 2)) ** 2)
    # Keep the paper smooth (no per-pixel noise) so checked-in synthetic PNGs stay small.
    lum = np.round((base + grad_x + grad_y - vignette) / 2.0) * 2.0
    rr = lum + rng.uniform(0, 5)
    gg = lum - rng.uniform(0, 3)
    bb = lum - rng.uniform(1, 10)
    if not warm:
        rr -= 4
    return np.stack([rr, gg, bb], axis=-1).clip(0, 255).astype(np.float32)


def render_glyph(font_path: str, char: str, rng: random.Random, size_hint: int) -> Image.Image:
    font = ImageFont.truetype(font_path, size_hint)
    canvas = Image.new("L", (size_hint * 3, size_hint * 3), 0)
    ImageDraw.Draw(canvas).text((size_hint, size_hint // 2), char, fill=255, font=font)
    arr = np.asarray(canvas)
    ys, xs = np.nonzero(arr > 24)
    if len(xs) == 0:
        return Image.new("L", (4, 4), 0)
    crop = canvas.crop((int(xs.min()), int(ys.min()), int(xs.max()) + 1, int(ys.max()) + 1))
    if rng.random() < 0.35:
        crop = crop.filter(ImageFilter.MaxFilter(3))
    if rng.random() < 0.16:
        crop = crop.filter(ImageFilter.MinFilter(3))
    angle = rng.uniform(-11.0, 11.0)
    crop = crop.rotate(angle, resample=Image.Resampling.BICUBIC, expand=True, fillcolor=0)
    arr = np.asarray(crop)
    ys, xs = np.nonzero(arr > 32)
    crop = crop.crop((int(xs.min()), int(ys.min()), int(xs.max()) + 1, int(ys.max()) + 1))
    return crop


def write_score(alpha: np.ndarray, text: str, font_path: str, rng: random.Random,
                center: tuple[float, float], target_height: float) -> list[tuple[float, float, float, float]]:
    glyph_imgs = []
    for _ch in text:
        g = render_glyph(font_path, _ch, rng, rng.randint(205, 250))
        scale_h = target_height * rng.uniform(0.90, 1.08) / g.height
        scale_w = scale_h * rng.uniform(0.86, 1.14)
        g = g.resize((max(2, round(g.width * scale_w)), max(2, round(g.height * scale_h))), Image.Resampling.LANCZOS)
        glyph_imgs.append(g)
    gap = target_height * rng.uniform(0.07, 0.25)
    total_w = sum(g.width for g in glyph_imgs) + gap * (len(glyph_imgs) - 1)
    x = center[0] - total_w / 2.0
    boxes = []
    top_limit = center[1] - target_height * 0.5
    for g in glyph_imgs:
        gy = top_limit + (target_height - g.height) * 0.55 + rng.uniform(-0.055, 0.055) * target_height
        gx = int(round(x))
        gyi = int(round(gy))
        arr = np.asarray(g).astype(np.float32) / 255.0
        x0, y0 = max(0, gx), max(0, gyi)
        x1, y1 = min(W, gx + g.width), min(H, gyi + g.height)
        if x1 > x0 and y1 > y0:
            patch = arr[y0 - gyi:y1 - gyi, x0 - gx:x1 - gx]
            alpha[y0:y1, x0:x1] = np.maximum(alpha[y0:y1, x0:x1], patch)
        boxes.append((x / W, gy / H, (x + g.width) / W, (gy + g.height) / H))
        x += g.width + gap
    return boxes


def composite(paper: np.ndarray, alpha: np.ndarray, ink: tuple[int, int, int], rng: random.Random,
              soften: float = 0.55) -> Image.Image:
    blur = Image.fromarray((alpha.clip(0, 1) * 255).astype(np.uint8)).filter(
        ImageFilter.GaussianBlur(rng.uniform(0.25, soften)))
    a = np.asarray(blur).astype(np.float32) / 255.0
    grain = np.random.default_rng(rng.randrange(1 << 30)).normal(1.0, 0.035, a.shape).clip(0.75, 1.0)
    a = (a * grain * rng.uniform(0.90, 0.99))[..., None]
    ink_arr = np.array(ink, dtype=np.float32)[None, None, :] * rng.uniform(0.88, 1.06)
    out = paper * (1.0 - a) + ink_arr * a
    img = Image.fromarray(out.clip(0, 255).astype(np.uint8))
    if rng.random() < 0.35:
        img = img.filter(ImageFilter.GaussianBlur(rng.uniform(0.2, 0.55)))
    return img


def boxes_center(boxes: list[tuple[float, float, float, float]]) -> list[float]:
    return [
        (min(b[0] for b in boxes) + max(b[2] for b in boxes)) / 2.0,
        (min(b[1] for b in boxes) + max(b[3] for b in boxes)) / 2.0,
    ]


def red_check(alpha: np.ndarray, center: tuple[int, int], size: int):
    im = Image.new("L", (W, H), 0)
    d = ImageDraw.Draw(im)
    cx, cy = center
    pts = [(cx - size, cy), (cx - size * 0.25, cy + size * 0.55), (cx + size, cy - size * 0.8)]
    d.line(pts, fill=255, width=max(4, size // 9), joint="curve")
    alpha[:] = np.maximum(alpha, np.asarray(im).astype(np.float32) / 255.0)


def red_underline(alpha: np.ndarray, rng: random.Random, box: tuple[float, float, float, float]):
    im = Image.new("L", (W, H), 0)
    x0 = int(box[0] * W) - 12
    x1 = int(box[2] * W) + 14
    y = int(box[3] * H) + rng.randint(9, 20)
    ImageDraw.Draw(im).line([(x0, y + rng.randint(-3, 3)), (x1, y + rng.randint(-3, 3))],
                            fill=255, width=rng.randint(4, 7))
    alpha[:] = np.maximum(alpha, np.asarray(im).astype(np.float32) / 255.0)


def printed_gray_header(img: Image.Image, rng: random.Random, fake_class: str):
    d = ImageDraw.Draw(img)
    try:
        font = ImageFont.truetype(os.path.join(FONT_DIR, "simhei.ttf"), 31)
        small = ImageFont.truetype(os.path.join(FONT_DIR, "simsun.ttc"), 24)
    except Exception:
        return
    gray = rng.randint(55, 100)
    d.text((70, 110 + rng.randint(-6, 6)), "课程考核登记表", fill=(gray, gray, gray), font=font)
    d.text((72, 170 + rng.randint(-5, 5)), f"{fake_class}    姓名：同学    学号：20260000",
           fill=(gray + 12, gray + 12, gray + 12), font=small)
    if rng.random() < 0.45:
        d.line([(70, 250 + rng.randint(-20, 40)), (820, 238 + rng.randint(-20, 50))],
               fill=(38, 72, 128), width=2)


def save(img: Image.Image, out: Path, fixture_id: str):
    img.save(out / "frames" / f"{fixture_id}.png", optimize=True)


def place_two_digit(rng: random.Random, value: int, height: float):
    layout = rng.choices(["top_right", "upper_mid", "right_mid", "lower_left", "center", "left_mid"],
                         weights=[62, 10, 8, 8, 6, 6])[0]
    if layout == "top_right":
        cx, cy = rng.uniform(0.72, 0.87) * W, rng.uniform(0.115, 0.245) * H
    elif layout == "upper_mid":
        cx, cy = rng.uniform(0.43, 0.67) * W, rng.uniform(0.105, 0.26) * H
    elif layout == "right_mid":
        cx, cy = rng.uniform(0.72, 0.9) * W, rng.uniform(0.34, 0.58) * H
    elif layout == "lower_left":
        cx, cy = rng.uniform(0.2, 0.42) * W, rng.uniform(0.70, 0.86) * H
    elif layout == "left_mid":
        cx, cy = rng.uniform(0.12, 0.3) * W, rng.uniform(0.34, 0.62) * H
    else:
        cx, cy = rng.uniform(0.38, 0.62) * W, rng.uniform(0.42, 0.60) * H
    return (cx, cy), (layout, cx / W, cy / H)


def main():
    global FONT_DIR
    ap = argparse.ArgumentParser()
    ap.add_argument("--out", default="app/src/test/resources/grade-fixtures")
    ap.add_argument("--fonts-dir", default="C:/Windows/Fonts")
    ap.add_argument("--seed", type=int, default=2026122602)
    ap.add_argument("--count", type=int, default=140)
    args = ap.parse_args()
    FONT_DIR = args.fonts_dir
    rng = random.Random(args.seed)
    out = Path(args.out)
    (out / "frames").mkdir(parents=True, exist_ok=True)
    fonts = [f for f in FONTS if os.path.exists(os.path.join(FONT_DIR, f))]
    entries = []
    specials = (
        ["two"] * 32 + ["single"] * 8 + ["hundred"] * 6 + ["multiple"] * 8 +
        ["empty"] * 8 + ["blue_ink"] * 6 + ["black_ink"] * 4 +
        ["check_only"] * 6 + ["underline_only"] * 4 +
        ["check_plus_score"] * 4 + ["underline_plus_score"] * 5 + ["red_printed_2026"] * 3
    )
    pos_values = list(range(10, 100)) + [rng.randint(10, 99) for _ in range(max(0, args.count - 140))]
    rng.shuffle(pos_values)
    specials = list(specials[:args.count])
    order = list(range(args.count))
    rng.shuffle(order)
    for i in order:
        mode = specials[i % len(specials)]
        pen_name = rng.choice(list(PENS.keys()))
        ink = PENS[pen_name]
        jitter = rng.randint(-13, 13)
        ink = tuple(int(max(8, min(250, c + jitter + rng.randint(-5, 5)))) for c in ink)
        paper = paper_background(rng, warm=rng.random() < 0.6)
        alpha = np.zeros((H, W), dtype=np.float32)
        font_path = os.path.join(FONT_DIR, rng.choice(fonts))
        entry = {"id": f"syn{i:03d}", "mode": mode, "pen": pen_name,
                 "difficulty": rng.choice(["easy", "easy", "medium", "medium", "hard"])}
        if mode in ("two", "check_plus_score", "underline_plus_score"):
            value = pos_values[i % len(pos_values)] if mode == "two" else rng.randint(10, 99)
            height = rng.uniform(70, 136)
            if entry["difficulty"] == "hard":
                height = rng.uniform(52, 76)
            center, (layout, nx, ny) = place_two_digit(rng, value, height)
            boxes = write_score(alpha, str(value), font_path, rng, center, height)
            entry.update({"expected_values": [value], "expected_layout": layout, "center_norm": [nx, ny]})
            if mode == "check_plus_score":
                red_check(alpha, (rng.randint(140, 400), rng.randint(820, 1040)), rng.randint(28, 52))
            if mode == "underline_plus_score":
                red_underline(alpha, rng, boxes[0])
        elif mode == "single":
            value = rng.randint(0, 9)
            height = rng.uniform(82, 138)
            center = (rng.uniform(.18, .84) * W, rng.uniform(.12, .62) * H)
            boxes = write_score(alpha, str(value), font_path, rng, center, height)
            entry.update({"expected_values": [value], "single_digit": True, "center_norm": boxes_center(boxes)})
        elif mode == "hundred":
            height = rng.uniform(66, 104)
            center = (rng.uniform(.67, .86) * W, rng.uniform(.12, .28) * H)
            boxes = write_score(alpha, "100", font_path, rng, center, height)
            entry.update({"expected_values": [100], "center_norm": boxes_center(boxes)})
        elif mode == "multiple":
            v1 = rng.randint(10, 99)
            v2 = rng.choice([v for v in range(10, 100) if v != v1])
            h = rng.uniform(70, 112)
            boxes1 = write_score(alpha, str(v1), font_path, rng, (rng.uniform(.72, .84) * W, rng.uniform(.15, .24) * H), h)
            font2 = os.path.join(FONT_DIR, rng.choice(fonts))
            boxes2 = write_score(alpha, str(v2), font2, rng, (rng.uniform(.16, .3) * W, rng.uniform(.64, .8) * H), h)
            entry.update({"expected_values": [v1, v2], "multi": True,
                          "centers_norm": [boxes_center(boxes1), boxes_center(boxes2)]})
        elif mode in ("empty", "blue_ink", "black_ink"):
            if mode != "empty":
                value = rng.randint(10, 99)
                blue = mode == "blue_ink"
                ink2 = ((rng.randint(20, 60), rng.randint(55, 100), rng.randint(115, 180)) if blue else
                        (rng.randint(20, 55), rng.randint(20, 50), rng.randint(20, 55)))
                height = rng.uniform(74, 128)
                center, _ = place_two_digit(rng, value, height)
                write_score(alpha, str(value), font_path, rng, center, height)
                ink = ink2
                entry.update({"expected_values": [], "negative_ink": mode})
            else:
                entry.update({"expected_values": [], "negative_ink": "none"})
        elif mode == "check_only":
            red_check(alpha, (rng.randint(220, 740), rng.randint(320, 900)), rng.randint(32, 64))
            entry.update({"expected_values": [], "negative_ink": "red_check"})
        elif mode == "underline_only":
            im = Image.new("L", (W, H), 0)
            y = rng.randint(300, 900)
            x0 = rng.randint(140, 340)
            ImageDraw.Draw(im).line([(x0, y), (x0 + rng.randint(180, 360), y + rng.randint(-10, 10))],
                                    fill=255, width=rng.randint(4, 7))
            alpha[:] = np.asarray(im).astype(np.float32) / 255.0
            entry.update({"expected_values": [], "negative_ink": "red_underline"})
        elif mode == "red_printed_2026":
            center = (rng.uniform(.3, .7) * W, rng.uniform(.15, .5) * H)
            print_font = os.path.join(FONT_DIR, rng.choice(["arial.ttf", "segoeuib.ttf", "calibriz.ttf"]))
            write_score(alpha, "2026", print_font, rng, center, rng.uniform(42, 68))
            entry.update({"expected_values": [], "negative_ink": "red_4_glyphs"})

        if mode in ("empty", "blue_ink", "black_ink"):
            img = Image.fromarray(paper.clip(0, 255).astype(np.uint8))
            printed_gray_header(img, rng, f"合成班{rng.randint(1, 9)}")
        else:
            img = composite(paper, alpha, ink, rng)
        save(img, out, entry["id"])
        entries.append(entry)
        if (i + 1) % 20 == 0:
            print("generated", i + 1, flush=True)
    manifest = {
        "synthetic_only": True,
        "note": "Font-rendered synthetic red-ink frames; NOT real teacher handwriting; no student data",
        "seed": 2026122602, "width": W, "height": H, "count": len(entries), "entries": entries,
    }
    with (out / "manifest.json").open("w", encoding="utf-8", newline="\n") as f:
        f.write(json.dumps(manifest, ensure_ascii=False, indent=1))
    # Plain TSV is easy to parse from JVM tests without depending on Android's org.json stub.
    rows = ["id\tmode\tpen\tdifficulty\texpected_values\tlayout\tcenter_x\tcenter_y"]
    for e in entries:
        cx, cy = e.get("center_norm", ["", ""])
        rows.append("\t".join([
            e["id"], e["mode"], e["pen"], e["difficulty"],
            ",".join(str(v) for v in e.get("expected_values", [])),
            e.get("expected_layout", ""), str(cx), str(cy),
        ]).rstrip("\t"))
    with (out / "manifest.tsv").open("w", encoding="utf-8", newline="\n") as f:
        f.write("\n".join(rows) + "\n")
    print("wrote", len(entries), "frames to", out, flush=True)


if __name__ == "__main__":
    main()
