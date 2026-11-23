"""Draws the Kafe TV app icon (illustrated kitten), the TV banner and the site's images (Pillow). Usage: python3 tools/make_art.py"""
import math
import os

from PIL import Image, ImageChops, ImageDraw, ImageFilter, ImageFont

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
FONT = os.path.join(ROOT, "app/assets/fonts/InterVariable.ttf")
STOPS = [(0.0, (255, 194, 122)), (0.5, (255, 122, 158)), (1.0, (154, 140, 255))]   # sunrise -> pink -> dusk


def gradient(w, h, angle=35, stops=STOPS):
    """Diagonal multi-stop gradient (computed at low res and smoothly scaled for speed)."""
    gw = min(w, 160)
    gh = max(1, round(gw * h / max(1, w)))
    img = Image.new("RGB", (gw, gh))
    px = img.load()
    a = math.radians(angle)
    dx, dy = math.cos(a), math.sin(a)
    lo = min(0, gw * dx, gh * dy, gw * dx + gh * dy)
    hi = max(0, gw * dx, gh * dy, gw * dx + gh * dy)
    for y in range(gh):
        for x in range(gw):
            t = ((x * dx + y * dy) - lo) / (hi - lo)
            for i in range(len(stops) - 1):
                t0, c0 = stops[i]
                t1, c1 = stops[i + 1]
                if t <= t1:
                    f = (t - t0) / (t1 - t0)
                    px[x, y] = tuple(round(c0[k] + (c1[k] - c0[k]) * f) for k in range(3))
                    break
    return img.resize((w, h), Image.BICUBIC) if (gw, gh) != (w, h) else img


def cubic_bezier(p0, p1, p2, p3, steps=36):
    """Evaluates a cubic Bezier curve segment."""
    pts = []
    for i in range(steps):
        t = i / steps
        mt = 1.0 - t
        x = (mt ** 3) * p0[0] + 3 * (mt ** 2) * t * p1[0] + 3 * mt * (t ** 2) * p2[0] + (t ** 3) * p3[0]
        y = (mt ** 3) * p0[1] + 3 * (mt ** 2) * t * p1[1] + 3 * mt * (t ** 2) * p2[1] + (t ** 3) * p3[1]
        pts.append((x, y))
    return pts


def bezier_loop(s, segs, steps=36):
    """Builds a closed polygon scaled by s from a list of (p0, p1, p2, p3) normalized cubic Bezier segments."""
    pts = []
    for p0, p1, p2, p3 in segs:
        sp0 = (p0[0] * s, p0[1] * s)
        sp1 = (p1[0] * s, p1[1] * s)
        sp2 = (p2[0] * s, p2[1] * s)
        sp3 = (p3[0] * s, p3[1] * s)
        pts.extend(cubic_bezier(sp0, sp1, sp2, sp3, steps))
    return pts


def fur_canvas(s, top_col, mid_col, bot_col, angle=65):
    """Soft 3D-shaded fur gradient canvas."""
    stops = [(0.0, top_col), (0.55, mid_col), (1.0, bot_col)]
    return gradient(s, s, angle=angle, stops=stops).convert("RGBA")


def shaded_part(s, mask, top_col=(255, 252, 250), mid_col=(252, 240, 244), bot_col=(230, 210, 236),
                rim_col=(185, 145, 195), blur_r=0.025, rim_strength=0.45):
    """Creates a softly shaded 3D layer from an L mask, with inner ambient occlusion along the edges."""
    base = fur_canvas(s, top_col, mid_col, bot_col, angle=68)
    inner = mask.filter(ImageFilter.GaussianBlur(s * blur_r))
    rim = Image.new("RGBA", (s, s), rim_col + (255,))
    edge_alpha = inner.point(lambda v: max(0, min(255, int((255 - v) * rim_strength))))
    base = Image.composite(rim, base, edge_alpha)
    base.putalpha(mask)
    return base


def cast_masked_shadow(target, caster_mask, receiver_mask, s, color=(110, 52, 100),
                       alpha_scale=0.30, blur=0.022, offset=(0.0, 0.016)):
    """Casts a soft blurred shadow of caster_mask onto target, clipped to receiver_mask."""
    ox, oy = int(s * offset[0]), int(s * offset[1])
    shifted = Image.new("L", (s, s), 0)
    shifted.paste(caster_mask, (ox, oy))
    sh_blur = shifted.filter(ImageFilter.GaussianBlur(s * blur))
    sh_alpha = ImageChops.multiply(sh_blur.point(lambda v: int(v * alpha_scale)), receiver_mask)
    sh = Image.new("RGBA", (s, s), color + (0,))
    sh.putalpha(sh_alpha)
    target.alpha_composite(sh)


def draw_cat(s):
    """Draws a graceful, non-emoji illustrated sitting kitten with 3D shading and jewel eyes on an s x s RGBA canvas."""
    cat = Image.new("RGBA", (s, s), (0, 0, 0, 0))

    # --- 1. Fluffy curled tail (graceful S-curve behind body on the right) ---
    tail_mask = Image.new("L", (s, s), 0)
    tail_pts = bezier_loop(s, [
        ((0.57, 0.83), (0.73, 0.84), (0.87, 0.75), (0.895, 0.59)),
        ((0.895, 0.59), (0.91, 0.48), (0.84, 0.42), (0.77, 0.45)),
        ((0.77, 0.45), (0.71, 0.48), (0.71, 0.56), (0.76, 0.61)),
        ((0.76, 0.61), (0.79, 0.65), (0.73, 0.74), (0.57, 0.74)),
    ])
    ImageDraw.Draw(tail_mask).polygon(tail_pts, fill=255)
    tail_layer = shaded_part(
        s, tail_mask,
        top_col=(254, 242, 247),
        mid_col=(240, 216, 236),
        bot_col=(208, 174, 216),
        rim_col=(168, 122, 180),
        blur_r=0.022,
    )
    # Warm rose-lilac point tint on the fluffy tail tip
    tail_tip_mask = Image.new("L", (s, s), 0)
    ImageDraw.Draw(tail_tip_mask).ellipse((s * 0.69, s * 0.40, s * 0.91, s * 0.60), fill=130)
    tail_tip_mask = tail_tip_mask.filter(ImageFilter.GaussianBlur(s * 0.035))
    tail_tip_col = Image.new("RGBA", (s, s), (220, 162, 198, 255))
    tail_layer = Image.composite(tail_tip_col, tail_layer, ImageChops.multiply(tail_tip_mask, tail_mask))
    cat.alpha_composite(tail_layer)

    # --- 2. Sitting body & sculpted front legs ---
    body_mask = Image.new("L", (s, s), 0)
    body_pts = bezier_loop(s, [
        ((0.35, 0.56), (0.295, 0.65), (0.285, 0.78), (0.335, 0.855)),
        ((0.335, 0.855), (0.375, 0.895), (0.625, 0.895), (0.665, 0.855)),
        ((0.665, 0.855), (0.715, 0.78), (0.705, 0.65), (0.65, 0.56)),
        ((0.65, 0.56), (0.57, 0.54), (0.43, 0.54), (0.35, 0.56)),
    ])
    ImageDraw.Draw(body_mask).polygon(body_pts, fill=255)
    cast_masked_shadow(cat, body_mask, tail_mask, s, color=(110, 52, 100), alpha_scale=0.35, blur=0.022, offset=(0.018, 0.01))

    body_layer = shaded_part(
        s, body_mask,
        top_col=(255, 251, 249),
        mid_col=(250, 236, 243),
        bot_col=(224, 198, 228),
        rim_col=(178, 136, 188),
        blur_r=0.028,
    )

    # Softly shaded vertical center cleavage between the two front legs (blurred, never a harsh line!)
    leg_groove = Image.new("L", (s, s), 0)
    lgd = ImageDraw.Draw(leg_groove)
    lgd.polygon([
        (s * 0.486, s * 0.70), (s * 0.514, s * 0.70),
        (s * 0.522, s * 0.88), (s * 0.478, s * 0.88)
    ], fill=175)
    # Soft haunch crease shadows on left and right sides
    lgd.arc((s * 0.31, s * 0.71, s * 0.44, s * 0.87), start=250, end=350, fill=140, width=int(s * 0.016))
    lgd.arc((s * 0.56, s * 0.71, s * 0.69, s * 0.87), start=190, end=290, fill=140, width=int(s * 0.016))
    leg_groove = leg_groove.filter(ImageFilter.GaussianBlur(s * 0.014))
    groove_col = Image.new("RGBA", (s, s), (182, 140, 192, 255))
    body_layer = Image.composite(groove_col, body_layer, ImageChops.multiply(leg_groove, body_mask))

    # --- 2b. Fluffy chest ruff (heart-like tuft of fur under the chin) ---
    ruff_mask = Image.new("L", (s, s), 0)
    ruff_pts = bezier_loop(s, [
        ((0.38, 0.60), (0.37, 0.66), (0.40, 0.705), (0.44, 0.725)),
        ((0.44, 0.725), (0.47, 0.742), (0.485, 0.760), (0.50, 0.765)),
        ((0.50, 0.765), (0.515, 0.760), (0.53, 0.742), (0.56, 0.725)),
        ((0.56, 0.725), (0.60, 0.705), (0.63, 0.66), (0.62, 0.60)),
        ((0.62, 0.60), (0.56, 0.58), (0.44, 0.58), (0.38, 0.60)),
    ])
    ImageDraw.Draw(ruff_mask).polygon(ruff_pts, fill=255)
    ruff_mask = ruff_mask.filter(ImageFilter.GaussianBlur(s * 0.004))
    cast_masked_shadow(body_layer, ruff_mask, body_mask, s, color=(155, 108, 168), alpha_scale=0.18, blur=0.018, offset=(0.0, 0.012))
    ruff_layer = shaded_part(
        s, ruff_mask,
        top_col=(255, 254, 253),
        mid_col=(254, 245, 248),
        bot_col=(242, 224, 242),
        rim_col=(205, 168, 212),
        blur_r=0.016,
        rim_strength=0.35,
    )
    body_layer.alpha_composite(ruff_layer)

    # --- 2c. Cute rounded front paws resting at the bottom ---
    paws_mask = Image.new("L", (s, s), 0)
    pd = ImageDraw.Draw(paws_mask)
    pd.ellipse((s * 0.365, s * 0.815, s * 0.494, s * 0.90), fill=255)
    pd.ellipse((s * 0.506, s * 0.815, s * 0.635, s * 0.90), fill=255)
    cast_masked_shadow(body_layer, paws_mask, body_mask, s, color=(145, 98, 158), alpha_scale=0.30, blur=0.012, offset=(0.0, -0.006))
    paws_layer = shaded_part(
        s, paws_mask,
        top_col=(255, 253, 252),
        mid_col=(252, 240, 246),
        bot_col=(230, 208, 234),
        rim_col=(182, 142, 192),
        blur_r=0.012,
    )
    # Tiny soft toe creases on each paw
    toe_mask = Image.new("L", (s, s), 0)
    td = ImageDraw.Draw(toe_mask)
    for tx in (0.412, 0.450, 0.550, 0.588):
        td.line((s * tx, s * 0.858, s * tx, s * 0.892), fill=150, width=max(2, int(s * 0.007)))
    toe_mask = toe_mask.filter(ImageFilter.GaussianBlur(s * 0.004))
    toe_col = Image.new("RGBA", (s, s), (185, 142, 194, 255))
    paws_layer = Image.composite(toe_col, paws_layer, ImageChops.multiply(toe_mask, paws_mask))
    body_layer.alpha_composite(paws_layer)
    cat.alpha_composite(body_layer)

    # --- 3. Sculpted feline head + soft fluffy cheeks + graceful ears ---
    head_mask = Image.new("L", (s, s), 0)
    head_pts = bezier_loop(s, [
        # Forehead dome center -> right ear inner base
        ((0.50, 0.215), (0.55, 0.215), (0.595, 0.228), (0.63, 0.25)),
        # Right ear inner edge up to soft rounded tip
        ((0.63, 0.25), (0.68, 0.16), (0.735, 0.11), (0.77, 0.12)),
        # Right ear tip -> gently convex outer edge down to upper cheek
        ((0.77, 0.12), (0.808, 0.132), (0.818, 0.265), (0.788, 0.365)),
        # Upper cheek -> plump, soft right cheek ruff
        ((0.788, 0.365), (0.815, 0.420), (0.822, 0.525), (0.745, 0.585)),
        # Right cheek -> soft rounded chin
        ((0.745, 0.585), (0.675, 0.638), (0.575, 0.652), (0.50, 0.652)),
        # Chin -> left cheek
        ((0.50, 0.652), (0.425, 0.652), (0.325, 0.638), (0.255, 0.585)),
        # Left cheek -> left upper cheek
        ((0.255, 0.585), (0.178, 0.525), (0.185, 0.420), (0.212, 0.365)),
        # Left upper cheek -> left ear outer edge up to tip
        ((0.212, 0.365), (0.182, 0.265), (0.192, 0.132), (0.23, 0.12)),
        # Left ear tip -> inner edge down to forehead
        ((0.23, 0.12), (0.265, 0.11), (0.32, 0.16), (0.37, 0.25)),
        # Left ear inner base -> forehead dome center
        ((0.37, 0.25), (0.405, 0.228), (0.45, 0.215), (0.50, 0.215)),
    ], steps=40)
    ImageDraw.Draw(head_mask).polygon(head_pts, fill=255)

    # Soft shadow of head cast onto chest & ruff
    cast_masked_shadow(cat, head_mask, body_mask, s, color=(110, 52, 100), alpha_scale=0.34, blur=0.024, offset=(0.0, 0.022))

    head_layer = shaded_part(
        s, head_mask,
        top_col=(255, 253, 251),
        mid_col=(253, 242, 246),
        bot_col=(232, 212, 236),
        rim_col=(186, 144, 196),
        blur_r=0.032,
    )

    # Subtle warm rose-lavender point shading on the ear tips & top of forehead
    ear_tint_mask = Image.new("L", (s, s), 0)
    etd = ImageDraw.Draw(ear_tint_mask)
    etd.ellipse((s * 0.15, s * 0.08, s * 0.36, s * 0.28), fill=145)
    etd.ellipse((s * 0.64, s * 0.08, s * 0.85, s * 0.28), fill=145)
    ear_tint_mask = ear_tint_mask.filter(ImageFilter.GaussianBlur(s * 0.045))
    ear_tint = Image.new("RGBA", (s, s), (224, 166, 198, 255))
    head_layer = Image.composite(ear_tint, head_layer, ImageChops.multiply(ear_tint_mask, head_mask))

    # --- 4. Inner ears (soft rose-pink gradient + 3D inner depth + fluffy fur tufts at the base) ---
    inner_ear_mask = Image.new("L", (s, s), 0)
    for side in (-1, 1):
        cx = 0.50
        ear_in = bezier_loop(s, [
            ((cx + side * 0.145, 0.275), (cx + side * 0.185, 0.195), (cx + side * 0.232, 0.150), (cx + side * 0.255, 0.160)),
            ((cx + side * 0.255, 0.160), (cx + side * 0.278, 0.170), (cx + side * 0.282, 0.265), (cx + side * 0.252, 0.345)),
            ((cx + side * 0.252, 0.345), (cx + side * 0.215, 0.355), (cx + side * 0.165, 0.320), (cx + side * 0.145, 0.275)),
        ])
        ImageDraw.Draw(inner_ear_mask).polygon(ear_in, fill=255)
    inner_ear_grad = gradient(
        s, s, angle=90,
        stops=[(0.0, (255, 174, 192)), (0.5, (242, 134, 164)), (1.0, (212, 98, 138))]
    ).convert("RGBA")
    # Soft inner shadow along the outer edge of the inner ear for 3D depth
    ie_blur = inner_ear_mask.filter(ImageFilter.GaussianBlur(s * 0.012))
    ie_rim = Image.new("RGBA", (s, s), (190, 78, 120, 255))
    ie_edge = ie_blur.point(lambda v: max(0, min(255, int((255 - v) * 0.45))))
    inner_ear_grad = Image.composite(ie_rim, inner_ear_grad, ie_edge)
    inner_ear_grad.putalpha(inner_ear_mask)
    head_layer.alpha_composite(inner_ear_grad)

    # Fluffy ivory ear tufts overlapping the bottom of each inner ear
    tuft_mask = Image.new("L", (s, s), 0)
    for side in (-1, 1):
        cx = 0.50
        tuft_pts = bezier_loop(s, [
            ((cx + side * 0.135, 0.275), (cx + side * 0.175, 0.285), (cx + side * 0.195, 0.305), (cx + side * 0.205, 0.325)),
            ((cx + side * 0.205, 0.325), (cx + side * 0.225, 0.315), (cx + side * 0.245, 0.325), (cx + side * 0.260, 0.350)),
            ((cx + side * 0.260, 0.350), (cx + side * 0.220, 0.375), (cx + side * 0.155, 0.340), (cx + side * 0.135, 0.275)),
        ])
        ImageDraw.Draw(tuft_mask).polygon(tuft_pts, fill=255)
    tuft_mask = tuft_mask.filter(ImageFilter.GaussianBlur(s * 0.003))
    tuft_col = Image.new("RGBA", (s, s), (254, 245, 248, 255))
    head_layer = Image.composite(tuft_col, head_layer, ImageChops.multiply(tuft_mask, head_mask))

    # Soft rosy cheek glow (airbrushed alpenglow blush)
    blush_mask = Image.new("L", (s, s), 0)
    bd = ImageDraw.Draw(blush_mask)
    bd.ellipse((s * 0.23, s * 0.475, s * 0.38, s * 0.575), fill=135)
    bd.ellipse((s * 0.62, s * 0.475, s * 0.77, s * 0.575), fill=135)
    blush_mask = blush_mask.filter(ImageFilter.GaussianBlur(s * 0.028))
    blush_col = Image.new("RGBA", (s, s), (255, 132, 164, 255))
    head_layer = Image.composite(blush_col, head_layer, ImageChops.multiply(blush_mask, head_mask))

    # Bright soft 3D highlight on forehead, brow, and muzzle cushions
    muzzle_hl = Image.new("L", (s, s), 0)
    mhd = ImageDraw.Draw(muzzle_hl)
    mhd.ellipse((s * 0.39, s * 0.48, s * 0.61, s * 0.625), fill=195)
    mhd.ellipse((s * 0.36, s * 0.25, s * 0.64, s * 0.43), fill=135)
    muzzle_hl = muzzle_hl.filter(ImageFilter.GaussianBlur(s * 0.025))
    pure_ivory = Image.new("RGBA", (s, s), (255, 254, 253, 255))
    head_layer = Image.composite(pure_ivory, head_layer, ImageChops.multiply(muzzle_hl, head_mask))

    # --- 5. Soulful Jewel Feline Eyes (big rounded almond shape, twilight-violet to rose-gold iris) ---
    for side in (-1, 1):
        ex = 0.50 + side * 0.145
        ey = 0.452
        # Big, expressive rounded-almond cat eye
        eye_pts = bezier_loop(s, [
            # Inner corner -> high rounded top arch -> outer corner
            ((ex - side * 0.070, ey + 0.012), (ex - side * 0.052, ey - 0.072), (ex + side * 0.038, ey - 0.076), (ex + side * 0.074, ey - 0.010)),
            # Outer corner -> full rounded lower lid -> inner corner
            ((ex + side * 0.074, ey - 0.010), (ex + side * 0.058, ey + 0.066), (ex - side * 0.042, ey + 0.068), (ex - side * 0.070, ey + 0.012)),
        ], steps=36)
        eye_mask = Image.new("L", (s, s), 0)
        ImageDraw.Draw(eye_mask).polygon(eye_pts, fill=255)

        # Rich multi-layered iris reflecting the sunset sky (deep twilight indigo top -> violet -> warm rose-amber glow bottom)
        eye_img = Image.new("RGBA", (s, s), (34, 22, 66, 255))
        ed = ImageDraw.Draw(eye_img)
        ed.ellipse(
            (s * (ex - 0.066), s * (ey - 0.050), s * (ex + 0.066), s * (ey + 0.064)),
            fill=(78, 58, 156, 255)
        )
        ed.ellipse(
            (s * (ex - 0.058), s * (ey - 0.018), s * (ex + 0.058), s * (ey + 0.062)),
            fill=(142, 104, 224, 255)
        )
        # Warm sunset rose-peach reflection crescent at the bottom of the iris
        ed.ellipse(
            (s * (ex - 0.045), s * (ey + 0.008), s * (ex + 0.045), s * (ey + 0.058)),
            fill=(238, 152, 204, 255)
        )
        ed.ellipse(
            (s * (ex - 0.032), s * (ey + 0.022), s * (ex + 0.032), s * (ey + 0.055)),
            fill=(255, 206, 178, 255)
        )
        eye_img = eye_img.filter(ImageFilter.GaussianBlur(s * 0.009))

        # Deep velvet pupil in center
        ed = ImageDraw.Draw(eye_img)
        pw, ph = 0.038, 0.048
        ed.ellipse(
            (s * (ex - pw), s * (ey - ph - 0.003), s * (ex + pw), s * (ey + ph - 0.003)),
            fill=(22, 14, 42, 255)
        )
        # Upper eyelid soft shadow across top of iris
        ed.chord(
            (s * (ex - 0.082), s * (ey - 0.082), s * (ex + 0.082), s * (ey + 0.008)),
            start=180, end=360, fill=(20, 12, 40, 130)
        )

        # Crisp main catchlight (upper-left) & secondary sparkle (lower-right)
        hx1 = ex - 0.025
        hy1 = ey - 0.024
        r1 = 0.021
        ed.ellipse((s * (hx1 - r1), s * (hy1 - r1), s * (hx1 + r1), s * (hy1 + r1)), fill=(255, 255, 255, 255))
        hx2 = ex + 0.024
        hy2 = ey + 0.024
        r2 = 0.010
        ed.ellipse((s * (hx2 - r2), s * (hy2 - r2), s * (hx2 + r2), s * (hy2 + r2)), fill=(255, 255, 255, 240))

        eye_img.putalpha(eye_mask)
        head_layer.alpha_composite(eye_img)

        # Graceful upper eyelash arch with a delicate outer wing
        lash_pts = bezier_loop(s, [
            ((ex - side * 0.072, ey + 0.013), (ex - side * 0.052, ey - 0.078), (ex + side * 0.042, ey - 0.082), (ex + side * 0.082, ey - 0.014)),
            ((ex + side * 0.082, ey - 0.014), (ex + side * 0.038, ey - 0.066), (ex - side * 0.048, ey - 0.062), (ex - side * 0.072, ey + 0.013)),
        ], steps=32)
        ImageDraw.Draw(head_layer).polygon(lash_pts, fill=(44, 26, 66, 255))

    # --- 6. Delicate rosy nose & sweet feline mouth ---
    hd = ImageDraw.Draw(head_layer)
    nose_pts = bezier_loop(s, [
        ((0.50, 0.514), (0.514, 0.510), (0.530, 0.514), (0.528, 0.525)),
        ((0.528, 0.525), (0.525, 0.536), (0.508, 0.547), (0.50, 0.551)),
        ((0.50, 0.551), (0.492, 0.547), (0.475, 0.536), (0.472, 0.525)),
        ((0.472, 0.525), (0.470, 0.514), (0.486, 0.510), (0.50, 0.514)),
    ], steps=20)
    hd.polygon(nose_pts, fill=(238, 110, 144, 255))
    # Tiny soft highlight on top of nose
    hd.ellipse((s * 0.490, s * 0.516, s * 0.510, s * 0.525), fill=(255, 185, 204, 190))

    # Gentle 'w' mouth curves using smooth Bezier strokes
    mouth_col = (105, 64, 96, 230)
    mw = max(2, int(s * 0.010))
    for side in (-1, 1):
        m_pts = cubic_bezier(
            (s * 0.50, s * 0.549),
            (s * (0.50 + side * 0.010), s * 0.576),
            (s * (0.50 + side * 0.045), s * 0.578),
            (s * (0.50 + side * 0.055), s * 0.560),
            steps=24,
        )
        hd.line(m_pts, fill=mouth_col, width=mw, joint="curve")

    cat.alpha_composite(head_layer)

    # --- 7. Delicate, tapered curved whiskers ---
    wd = ImageDraw.Draw(cat)
    w_col = (255, 250, 252, 185)
    ww = max(2, int(s * 0.007))
    for side in (-1, 1):
        for y0, y1, y2, x_end in (
            (0.518, 0.506, 0.516, 0.335),
            (0.542, 0.540, 0.556, 0.315),
        ):
            w_pts = cubic_bezier(
                (s * (0.50 + side * 0.185), s * y0),
                (s * (0.50 + side * 0.24), s * y1),
                (s * (0.50 + side * 0.29), s * y2),
                (s * (0.50 + side * x_end), s * (y2 + 0.010)),
                steps=20,
            )
            wd.line(w_pts, fill=w_col, width=ww)

    return cat


def mark(size, bg=True):
    """The Kafe TV mark: an illustrated sitting kitten, on the gradient squircle (bg) or alone."""
    s = min(max(size * 4, 768), 1024)
    img = gradient(s, s).convert("RGBA") if bg else Image.new("RGBA", (s, s), (0, 0, 0, 0))
    if bg:
        mask = Image.new("L", (s, s), 0)
        ImageDraw.Draw(mask).rounded_rectangle((0, 0, s - 1, s - 1), radius=int(s * 0.23), fill=255)
        img.putalpha(mask)
    layer = draw_cat(s)
    if bg:
        shadow = layer.copy().filter(ImageFilter.GaussianBlur(s * 0.025))
        tint = Image.new("RGBA", (s, s), (95, 28, 65, 0))
        tint.putalpha(shadow.getchannel("A").point(lambda v: int(v * 0.30)))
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
    m = mark(int(h * 0.64 * s), bg=False)
    d = ImageDraw.Draw(img)
    f = font(int(h * 0.17 * s), 650)
    text = "Kafe TV"
    box = d.textbbox((0, 0), text, font=f)
    gap = int(w * 0.020 * s)
    total = m.width + gap + (box[2] - box[0])
    x = (w * s - total) // 2
    # Subtle drop shadow behind the cat mark on the banner
    shadow = m.copy().filter(ImageFilter.GaussianBlur(h * s * 0.015))
    tint = Image.new("RGBA", m.size, (95, 28, 65, 0))
    tint.putalpha(shadow.getchannel("A").point(lambda v: int(v * 0.28)))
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
