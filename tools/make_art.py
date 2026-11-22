"""Draws the Kafe TV app icon (cat emoji style), the TV banner and the site's images (Pillow). Usage: python3 tools/make_art.py"""
import math
import os

from PIL import Image, ImageDraw, ImageFilter, ImageFont

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
FONT = os.path.join(ROOT, "app/assets/fonts/InterVariable.ttf")
STOPS = [(0.0, (255, 194, 122)), (0.5, (255, 122, 158)), (1.0, (154, 140, 255))]   # sunrise -> pink -> dusk


def gradient(w, h, angle=35):
    """Diagonal three-color gradient."""
    img = Image.new("RGB", (w, h))
    px = img.load()
    a = math.radians(angle)
    dx, dy = math.cos(a), math.sin(a)
    lo = min(0, w * dx, h * dy, w * dx + h * dy)
    hi = max(0, w * dx, h * dy, w * dx + h * dy)
    for y in range(h):
        for x in range(w):
            t = ((x * dx + y * dy) - lo) / (hi - lo)
            for i in range(len(STOPS) - 1):
                t0, c0 = STOPS[i]
                t1, c1 = STOPS[i + 1]
                if t <= t1:
                    f = (t - t0) / (t1 - t0)
                    px[x, y] = tuple(round(c0[k] + (c1[k] - c0[k]) * f) for k in range(3))
                    break
    return img


def cat_gradient(w, h):
    """Warm golden-yellow vertical gradient for the cat face emoji."""
    img = Image.new("RGBA", (w, h), (0, 0, 0, 0))
    px = img.load()
    top = (255, 224, 102)
    mid = (255, 198, 66)
    bot = (247, 166, 45)
    for y in range(h):
        t = y / max(1, h - 1)
        if t < 0.55:
            f = t / 0.55
            c = tuple(round(top[k] + (mid[k] - top[k]) * f) for k in range(3))
        else:
            f = (t - 0.55) / 0.45
            c = tuple(round(mid[k] + (bot[k] - mid[k]) * f) for k in range(3))
        for x in range(w):
            px[x, y] = (c[0], c[1], c[2], 255)
    return img


def rounded_poly(draw, pts, r, fill):
    """Draws a polygon with softly rounded corners."""
    draw.polygon(pts, fill=fill)
    for x, y in pts:
        draw.ellipse((x - r, y - r, x + r, y + r), fill=fill)
    n = len(pts)
    for i in range(n):
        p0, p1 = pts[i], pts[(i + 1) % n]
        draw.line((p0, p1), fill=fill, width=int(r * 2))


def draw_cat_face(s):
    """Draws a cute, crisp emoji-style cat face on a transparent s x s RGBA canvas."""
    # Silhouette mask for the golden cat head + ears
    mask = Image.new("L", (s, s), 0)
    md = ImageDraw.Draw(mask)
    er = s * 0.042
    # Left ear
    left_ear = [(s * 0.21, s * 0.46), (s * 0.23, s * 0.17), (s * 0.44, s * 0.29)]
    # Right ear
    right_ear = [(s * 0.79, s * 0.46), (s * 0.77, s * 0.17), (s * 0.56, s * 0.29)]
    rounded_poly(md, left_ear, er, 255)
    rounded_poly(md, right_ear, er, 255)
    # Main rounded face + plump cheeks
    md.ellipse((s * 0.17, s * 0.27, s * 0.83, s * 0.84), fill=255)
    md.ellipse((s * 0.15, s * 0.42, s * 0.85, s * 0.82), fill=255)

    cat = cat_gradient(s, s)
    cat.putalpha(mask)

    d = ImageDraw.Draw(cat)

    # Inner pink ears
    pink_ear = (255, 148, 168, 255)
    ier = s * 0.022
    rounded_poly(d, [(s * 0.255, s * 0.40), (s * 0.268, s * 0.235), (s * 0.39, s * 0.315)], ier, pink_ear)
    rounded_poly(d, [(s * 0.745, s * 0.40), (s * 0.732, s * 0.235), (s * 0.61, s * 0.315)], ier, pink_ear)

    # Subtle cream muzzle highlight
    muzzle = (255, 240, 185, 190)
    d.ellipse((s * 0.34, s * 0.55, s * 0.66, s * 0.79), fill=muzzle)

    # Tabby stripes on forehead (classic cat emoji detail)
    stripe = (212, 128, 28, 255)
    sw = max(2, int(s * 0.030))
    # Center stripe
    d.rounded_rectangle((s * 0.483, s * 0.27, s * 0.517, s * 0.39), radius=sw // 2, fill=stripe)
    # Side stripes
    d.rounded_rectangle((s * 0.415, s * 0.28, s * 0.448, s * 0.375), radius=sw // 2, fill=stripe)
    d.rounded_rectangle((s * 0.552, s * 0.28, s * 0.585, s * 0.375), radius=sw // 2, fill=stripe)

    # Soft rosy cheeks
    cheek = (255, 130, 145, 110)
    d.ellipse((s * 0.22, s * 0.58, s * 0.34, s * 0.66), fill=cheek)
    d.ellipse((s * 0.66, s * 0.58, s * 0.78, s * 0.66), fill=cheek)

    # Expressive dark eyes with cute catchlights
    eye_color = (42, 30, 26, 255)
    ew, eh = s * 0.056, s * 0.068
    for ex in (s * 0.365, s * 0.635):
        ey = s * 0.525
        d.ellipse((ex - ew, ey - eh, ex + ew, ey + eh), fill=eye_color)
        # Big sparkle highlight
        hr = s * 0.020
        d.ellipse((ex - ew * 0.38 - hr, ey - eh * 0.38 - hr, ex - ew * 0.38 + hr, ey - eh * 0.38 + hr),
                  fill=(255, 255, 255, 255))
        # Small secondary highlight
        hr2 = s * 0.010
        d.ellipse((ex + ew * 0.30 - hr2, ey + eh * 0.30 - hr2, ex + ew * 0.30 + hr2, ey + eh * 0.30 + hr2),
                  fill=(255, 255, 255, 210))

    # Cute pink triangle nose
    nose = (238, 108, 128, 255)
    nr = s * 0.014
    rounded_poly(d, [(s * 0.468, s * 0.605), (s * 0.532, s * 0.605), (s * 0.50, s * 0.642)], nr, nose)

    # Sweet 'w' cat mouth
    mouth_color = (82, 48, 36, 255)
    mw = max(2, int(s * 0.022))
    # Two smile arcs meeting under the nose
    d.arc((s * 0.405, s * 0.615, s * 0.505, s * 0.715), start=15, end=155, fill=mouth_color, width=mw)
    d.arc((s * 0.495, s * 0.615, s * 0.595, s * 0.715), start=25, end=165, fill=mouth_color, width=mw)
    # Short vertical bridge from nose to mouth
    d.line((s * 0.50, s * 0.640, s * 0.50, s * 0.678), fill=mouth_color, width=mw)

    # Whiskers (3 on each side)
    whisker_color = (115, 68, 36, 235)
    ww = max(2, int(s * 0.020))
    for side in (-1, 1):
        cx = s * 0.50
        for dy0, dy1 in ((-0.025, -0.055), (0.015, 0.015), (0.055, 0.085)):
            x0 = cx + side * s * 0.23
            y0 = s * (0.60 + dy0)
            x1 = cx + side * s * 0.39
            y1 = s * (0.60 + dy1)
            d.line((x0, y0, x1, y1), fill=whisker_color, width=ww)
            # Round whisker caps
            r = ww / 2
            d.ellipse((x0 - r, y0 - r, x0 + r, y0 + r), fill=whisker_color)
            d.ellipse((x1 - r, y1 - r, x1 + r, y1 + r), fill=whisker_color)

    return cat


def mark(size, bg=True):
    """The Kafe TV mark: a cute cat emoji face, on the gradient squircle (bg) or alone."""
    s = max(size * 4, 256)
    img = gradient(s, s).convert("RGBA") if bg else Image.new("RGBA", (s, s), (0, 0, 0, 0))
    if bg:
        mask = Image.new("L", (s, s), 0)
        ImageDraw.Draw(mask).rounded_rectangle((0, 0, s - 1, s - 1), radius=int(s * 0.23), fill=255)
        img.putalpha(mask)
    layer = draw_cat_face(s)
    if bg:
        shadow = layer.copy().filter(ImageFilter.GaussianBlur(s * 0.025))
        tint = Image.new("RGBA", (s, s), (100, 30, 65, 0))
        tint.putalpha(shadow.getchannel("A").point(lambda v: int(v * 0.28)))
        img.alpha_composite(tint, (0, int(s * 0.018)))
    img.alpha_composite(layer)
    return img.resize((size, size), Image.LANCZOS)


def font(px, weight=600):
    f = ImageFont.truetype(FONT, px)
    try:
        axes = f.get_variation_axes()
        values = []
        for a in axes:
            name = a["name"] if isinstance(a["name"], str) else a["name"].decode()
            values.append(weight if "eight" in name else 32 if "ptical" in name else a.get("default", 0))
        f.set_variation_by_axes(values)
    except Exception:
        pass
    return f


def banner(w=640, h=360):
    s = 4
    img = gradient(w * s, h * s, angle=20).convert("RGBA")
    m = mark(int(h * 0.56 * s), bg=False)
    d = ImageDraw.Draw(img)
    f = font(int(h * 0.17 * s), 650)
    text = "Kafe TV"
    box = d.textbbox((0, 0), text, font=f)
    gap = int(w * 0.025 * s)
    total = m.width + gap + (box[2] - box[0])
    x = (w * s - total) // 2
    # Subtle drop shadow behind the cat mark on the banner
    shadow = m.copy().filter(ImageFilter.GaussianBlur(h * s * 0.015))
    tint = Image.new("RGBA", m.size, (100, 30, 65, 0))
    tint.putalpha(shadow.getchannel("A").point(lambda v: int(v * 0.25)))
    my = int((h * s - m.height) / 2)
    img.alpha_composite(tint, (x, my + int(h * s * 0.012)))
    img.alpha_composite(m, (x, my))
    y = (h * s - (box[3] - box[1])) // 2 - box[1]
    d.text((x + m.width + gap - box[0], y), text, font=f, fill=(255, 255, 255, 255))
    return img.resize((w, h), Image.LANCZOS)


if __name__ == "__main__":
    res = os.path.join(ROOT, "app/res/drawable-nodpi")
    os.makedirs(res, exist_ok=True)
    mark(192).save(os.path.join(res, "icon.png"))
    banner().save(os.path.join(res, "banner.png"))
    site = os.path.join(ROOT, "docs/assets")
    os.makedirs(site, exist_ok=True)
    mark(512).save(os.path.join(site, "icon-512.png"))
    mark(180).save(os.path.join(site, "apple-touch-icon.png"))
    mark(64).save(os.path.join(site, "favicon-64.png"))
    # LG webOS & Samsung Tizen icons
    mark(80).save(os.path.join(ROOT, "webos/icon.png"))
    mark(130).save(os.path.join(ROOT, "webos/largeIcon.png"))
    mark(512).save(os.path.join(ROOT, "tizen/icon.png"))
    print("ok")
