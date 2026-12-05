#!/usr/bin/env python3
"""Generates launcher icons + the 320x180 Android TV banner from the site's icon-512.png."""
import os
from PIL import Image, ImageDraw, ImageFont

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.dirname(HERE)
SRC = os.path.join(ROOT, "..", "assets-src", "icon-512.png")
RES = os.path.join(ROOT, "app", "src", "main", "res")
FONT = os.path.join(ROOT, "app", "src", "main", "assets", "fonts", "Oswald-Bold.ttf")
FONT_R = os.path.join(ROOT, "app", "src", "main", "assets", "fonts", "Oswald-Regular.ttf")
BG = (10, 14, 24)
YELLOW = (250, 204, 21)

icon = Image.open(SRC).convert("RGBA")

for d, px in {"mdpi": 48, "hdpi": 72, "xhdpi": 96, "xxhdpi": 144, "xxxhdpi": 192}.items():
    out = os.path.join(RES, f"mipmap-{d}")
    os.makedirs(out, exist_ok=True)
    icon.resize((px, px), Image.LANCZOS).save(os.path.join(out, "ic_launcher.png"))

# icon glyph with its dark background knocked out (for compositing onto the banner)
glyph = icon.crop((40, 40, 472, 472))
px = glyph.load()
for yy in range(glyph.size[1]):
    for xx in range(glyph.size[0]):
        r, g, b, a = px[xx, yy]
        lum = max(r, g, b)
        px[xx, yy] = (r, g, b, 0 if lum < 60 else min(255, int((lum - 60) * 2.2)))

def banner(w, h):
    s = 4 * w // 320  # supersample, scaled to output size
    W, H = w * s, h * s
    img = Image.new("RGB", (W, H), BG)
    d = ImageDraw.Draw(img)
    # CRT scanlines
    for y in range(0, H, 3 * s):
        d.line([(0, y), (W, y)], fill=(16, 22, 38), width=s)
    # yellow frame
    d.rounded_rectangle([3 * s, 3 * s, W - 3 * s, H - 3 * s], radius=14 * s, outline=YELLOW, width=3 * s)
    # icon on the left
    isz = int(H * 0.58)
    gl = glyph.resize((isz, isz), Image.LANCZOS)
    img.paste(gl, (int(16 * s), (H - isz) // 2), gl)
    x0 = 14 * s + isz + 12 * s
    avail = W - x0 - 14 * s
    size = 60 * s
    while size > 10:
        f = ImageFont.truetype(FONT, size)
        if d.textlength("SLAMVISION", font=f) <= avail:
            break
        size -= s
    f = ImageFont.truetype(FONT, size)
    tb = d.textbbox((0, 0), "SLAMVISION", font=f)
    th = tb[3] - tb[1]
    fs = ImageFont.truetype(FONT_R, int(size * 0.36))
    sub = "24/7 WRESTLING CABLE"
    sb = d.textbbox((0, 0), sub, font=fs)
    total = th + 8 * s + (sb[3] - sb[1])
    y = (H - total) // 2 - tb[1]
    d.text((x0, y), "SLAMVISION", font=f, fill=YELLOW)
    d.text((x0, y + tb[1] + th + 8 * s - sb[1]), sub, font=fs, fill=(226, 232, 240))
    return img.resize((w, h), Image.LANCZOS)

os.makedirs(os.path.join(RES, "drawable-xhdpi"), exist_ok=True)
banner(320, 180).save(os.path.join(RES, "drawable-xhdpi", "banner.png"))
print("ok")
