#!/usr/bin/env python3
"""
Unciv-LLM Portrait Layer Builder (v1.4.1)
-----------------------------------------
Converts any single portrait image (`base.jpg` / `base.png`) inside `leader-portraits/<Leader>/`
into a crisp 512x512 `base.png` plus same-canvas transparent overlays:
  - eyes_blink.png
  - mouth_slight.png
  - mouth_ah.png
  - mouth_oh.png
  - mouth_ee.png

Usage:
    python tools/build_portrait_layers.py leader-portraits
"""
import json
import os
import sys
from PIL import Image, ImageDraw, ImageFilter

SIZE = 512


def hex_to_rgba(hex_str, alpha=255):
    h = hex_str.lstrip("#")
    return (int(h[0:2], 16), int(h[2:4], 16), int(h[4:6], 16), alpha)


def draw_soft_ellipse(canvas, cx, cy, rw, rh, rgba, blur=2.2):
    layer = Image.new("RGBA", canvas.size, (0, 0, 0, 0))
    d = ImageDraw.Draw(layer)
    d.ellipse([cx - rw, cy - rh, cx + rw, cy + rh], fill=rgba)
    if blur > 0:
        layer = layer.filter(ImageFilter.GaussianBlur(radius=blur))
    canvas.alpha_composite(layer)


def generate_for_folder(folder):
    src = None
    for name in ("base.png", "base.jpg", "base.jpeg"):
        p = os.path.join(folder, name)
        if os.path.isfile(p):
            src = p
            break
    if not src:
        return False

    cfg_path = os.path.join(folder, "face.json")
    cfg = {}
    if os.path.isfile(cfg_path):
        with open(cfg_path, "r", encoding="utf-8") as f:
            cfg = json.load(f)

    img = Image.open(src).convert("RGBA").resize((SIZE, SIZE), Image.Resampling.LANCZOS)
    img.save(os.path.join(folder, "base.png"), "PNG", optimize=True)

    skin = hex_to_rgba(cfg.get("skinHex", "#DFB28E"), 245)
    crease = (int(skin[0] * 0.42), int(skin[1] * 0.36), int(skin[2] * 0.32), 210)
    lip = hex_to_rgba(cfg.get("lipHex", "#B86E5A"), 235)
    lip_hi = (min(255, int(lip[0] * 1.12)), min(255, int(lip[1] * 1.08)), min(255, int(lip[2] * 1.05)), 225)
    cavity = (42, 18, 18, 245)
    teeth = (242, 236, 224, 200)

    blink = Image.new("RGBA", (SIZE, SIZE), (0, 0, 0, 0))
    ew = cfg.get("eyeWidth", 0.085) * SIZE * 0.55
    eh = cfg.get("eyeHeight", 0.036) * SIZE * 0.62
    for ex_k, ey_k in (("leftEyeX", "leftEyeY"), ("rightEyeX", "rightEyeY")):
        ex = cfg.get(ex_k, 0.43 if "left" in ex_k else 0.57) * SIZE
        ey = cfg.get(ey_k, 0.36) * SIZE
        draw_soft_ellipse(blink, ex, ey, ew, eh, skin, blur=2.5)
        draw_soft_ellipse(blink, ex, ey + eh * 0.18, ew * 0.92, eh * 0.22, crease, blur=1.2)
    blink.save(os.path.join(folder, "eyes_blink.png"), "PNG", optimize=True)

    mx = cfg.get("mouthX", 0.50) * SIZE
    my = cfg.get("mouthY", 0.50) * SIZE
    mw = cfg.get("mouthWidth", 0.115) * SIZE
    mh = cfg.get("mouthHeight", 0.045) * SIZE

    shapes = {
        "mouth_slight.png": (0.78, 0.48, False),
        "mouth_ee.png": (1.06, 0.58, True),
        "mouth_oh.png": (0.62, 0.92, False),
        "mouth_ah.png": (0.95, 1.05, True),
    }
    for fname, (ws, hs, show_teeth) in shapes.items():
        canvas = Image.new("RGBA", (SIZE, SIZE), (0, 0, 0, 0))
        rw = mw * ws * 0.5
        rh = max(5.0, mh * hs * 0.5)
        draw_soft_ellipse(canvas, mx, my + rh * 0.12, rw * 1.18, rh * 1.24, lip, blur=2.0)
        draw_soft_ellipse(canvas, mx, my + rh * 0.04, rw * 0.95, rh * 0.88, cavity, blur=1.2)
        if show_teeth:
            draw_soft_ellipse(canvas, mx, my - rh * 0.32, rw * 0.65, rh * 0.28, teeth, blur=1.0)
        draw_soft_ellipse(canvas, mx, my + rh * 0.72, rw * 0.84, rh * 0.34, lip_hi, blur=1.6)
        canvas.save(os.path.join(folder, fname), "PNG", optimize=True)

    return True


def main():
    root = sys.argv[1] if len(sys.argv) > 1 else "leader-portraits"
    if not os.path.isdir(root):
        print(f"Directory not found: {root}")
        sys.exit(1)
    built = 0
    for entry in sorted(os.listdir(root)):
        full = os.path.join(root, entry)
        if os.path.isdir(full) and generate_for_folder(full):
            print(f"Built layers for: {entry}")
            built += 1
    print(f"Done. Generated layers for {built} leader portrait(s).")


if __name__ == "__main__":
    main()
