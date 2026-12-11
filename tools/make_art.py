"""Generates Kafe TV Android TV icons (legacy mipmaps, adaptive foreground, settings icon),
multi-density 16:9 TV banners, and GitHub README icon from icon/ source artwork (Pillow).

Usage: python3 tools/make_art.py
"""
import os

from PIL import Image, ImageDraw, ImageFilter

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
SRC_DIR = os.path.join(ROOT, "icon")
ICON_SRC = os.path.join(SRC_DIR, "kafe-icon.jpeg")
BANNER_SRC = os.path.join(SRC_DIR, "kafe-banner.jpeg")

# Android legacy launcher icon densities (48dp base)
MIPMAP_ICONS = {
    "mipmap-mdpi": 48,
    "mipmap-hdpi": 72,
    "mipmap-xhdpi": 96,
    "mipmap-xxhdpi": 144,
    "mipmap-xxxhdpi": 192,
}

# Android Adaptive Icon foreground densities (108dp base)
MIPMAP_FOREGROUNDS = {
    "mipmap-mdpi": 108,
    "mipmap-hdpi": 162,
    "mipmap-xhdpi": 216,
    "mipmap-xxhdpi": 324,
    "mipmap-xxxhdpi": 432,
}

# Android TV Leanback banner densities (320x180dp base, 16:9)
BANNER_SIZES = {
    "drawable-xhdpi": (640, 360),
    "drawable-xxhdpi": (960, 540),
    "drawable-xxxhdpi": (1280, 720),
}


def make_squircle(src: Image.Image, size: int, radius_ratio: float = 0.22) -> Image.Image:
    """Renders a crisp, anti-aliased rounded-square (squircle) RGBA icon."""
    work_size = max(size * 4, 512)
    img = src.convert("RGBA").resize((work_size, work_size), Image.LANCZOS)
    mask = Image.new("L", (work_size, work_size), 0)
    radius = int(round(work_size * radius_ratio))
    ImageDraw.Draw(mask).rounded_rectangle(
        (0, 0, work_size - 1, work_size - 1), radius=radius, fill=255
    )
    img.putalpha(mask)
    return img.resize((size, size), Image.LANCZOS)


def make_adaptive_foreground(src: Image.Image, size: int, safe_scale: float = 0.68) -> Image.Image:
    """Places the square icon inside Android's 108dp adaptive safe zone with a subtle outer feather
    so the artwork blends smoothly into @color/ic_launcher_background (#141933) without clipping."""
    work_size = max(size * 2, 432)
    inner = int(round(work_size * safe_scale))
    art = src.convert("RGBA").resize((inner, inner), Image.LANCZOS)

    # Subtle outer border feather so the remote control and ears stay 100% opaque while edges blend cleanly
    pad = max(3, int(round(inner * 0.035)))
    feather = Image.new("L", (inner, inner), 0)
    ImageDraw.Draw(feather).rounded_rectangle(
        (pad, pad, inner - 1 - pad, inner - 1 - pad),
        radius=int(round(inner * 0.12)),
        fill=255,
    )
    feather = feather.filter(ImageFilter.GaussianBlur(radius=pad * 0.45))
    art.putalpha(feather)

    canvas = Image.new("RGBA", (work_size, work_size), (0, 0, 0, 0))
    offset = (work_size - inner) // 2
    canvas.alpha_composite(art, (offset, offset))
    return canvas.resize((size, size), Image.LANCZOS)


def make_banner(src: Image.Image, size: tuple[int, int]) -> Image.Image:
    """Resizes the 16:9 TV banner with high-quality Lanczos resampling."""
    return src.convert("RGB").resize(size, Image.LANCZOS)


def save_png(img: Image.Image, path: str) -> None:
    os.makedirs(os.path.dirname(path), exist_ok=True)
    img.save(path, format="PNG", optimize=True)


def save_webp(img: Image.Image, path: str, quality: int = 90) -> None:
    os.makedirs(os.path.dirname(path), exist_ok=True)
    img.save(path, format="WEBP", quality=quality, method=6)


def main() -> None:
    if not os.path.isfile(ICON_SRC):
        raise FileNotFoundError(f"Missing source icon: {ICON_SRC}")
    if not os.path.isfile(BANNER_SRC):
        raise FileNotFoundError(f"Missing source banner: {BANNER_SRC}")

    res_dir = os.path.join(ROOT, "app", "res")
    gh_dir = os.path.join(ROOT, ".github")

    with Image.open(ICON_SRC) as icon_src:
        icon_src.load()
        for bucket, size in MIPMAP_ICONS.items():
            save_png(make_squircle(icon_src, size), os.path.join(res_dir, bucket, "ic_launcher.png"))
        for bucket, size in MIPMAP_FOREGROUNDS.items():
            save_png(
                make_adaptive_foreground(icon_src, size),
                os.path.join(res_dir, bucket, "ic_launcher_foreground.png"),
            )
        # SettingsActivity (drawn up to 360x360px on 1080p) and SleepOverlay notification icon
        save_png(make_squircle(icon_src, 384), os.path.join(res_dir, "drawable-nodpi", "icon.png"))
        # GitHub / README icon
        save_png(make_squircle(icon_src, 512), os.path.join(gh_dir, "icon-512.png"))

    with Image.open(BANNER_SRC) as banner_src:
        banner_src.load()
        for bucket, dims in BANNER_SIZES.items():
            save_webp(make_banner(banner_src, dims), os.path.join(res_dir, bucket, "banner.webp"))

    print("ok")


if __name__ == "__main__":
    main()
