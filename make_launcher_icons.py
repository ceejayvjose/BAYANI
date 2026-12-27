"""Build Android legacy + adaptive launcher icons from the supplied artwork."""
from pathlib import Path
from PIL import Image, ImageDraw, ImageFilter

ROOT = Path(__file__).resolve().parent
DESIGN = ROOT / "design"
SRC = DESIGN / "app-icon-source.jpg"
RES = ROOT / "res"
N = 1080

src = Image.open(SRC).convert("RGB")
assert src.size == (2048, 2048), src.size

# Adaptive layers use the standard 108dp canvas. The launcher displays the
# central 72dp, so the full-bleed artwork becomes a bold, closely-cropped icon.
foreground = src.resize((N, N), Image.Resampling.LANCZOS).convert("RGBA")
background = src.resize((N, N), Image.Resampling.LANCZOS).filter(ImageFilter.GaussianBlur(36))
background = Image.alpha_composite(background.convert("RGBA"), Image.new("RGBA", (N, N), (24, 8, 4, 55)))

# Save adaptive layers at all density buckets.
for bucket, size in {"mdpi": 108, "hdpi": 162, "xhdpi": 216, "xxhdpi": 324, "xxxhdpi": 432}.items():
    out = RES / f"drawable-{bucket}"
    out.mkdir(parents=True, exist_ok=True)
    background.resize((size, size), Image.Resampling.LANCZOS).save(out / "ic_launcher_background.png", optimize=True)
    foreground.resize((size, size), Image.Resampling.LANCZOS).save(out / "ic_launcher_foreground.png", optimize=True)

# Legacy icons mirror what adaptive icons display: the central 72/108 of the
# layer, with rounded-square (regular) and circle (round) masks.
visible = foreground.crop(((N - 720) // 2, (N - 720) // 2, (N + 720) // 2, (N + 720) // 2))
for bucket, size in {"mdpi": 48, "hdpi": 72, "xhdpi": 96, "xxhdpi": 144, "xxxhdpi": 192}.items():
    out = RES / f"mipmap-{bucket}"
    out.mkdir(parents=True, exist_ok=True)
    big = visible.resize((size * 4, size * 4), Image.Resampling.LANCZOS).convert("RGBA")
    for name, mask in (("ic_launcher.png", "rounded"), ("ic_launcher_round.png", "circle")):
        m = Image.new("L", (size * 4, size * 4), 0)
        d = ImageDraw.Draw(m)
        if mask == "circle":
            d.ellipse((0, 0, size * 4 - 1, size * 4 - 1), fill=255)
        else:
            d.rounded_rectangle((0, 0, size * 4 - 1, size * 4 - 1), radius=round(size * 4 * 0.22), fill=255)
        m = m.resize((size, size), Image.Resampling.LANCZOS)
        small = visible.resize((size, size), Image.Resampling.LANCZOS).convert("RGBA")
        result = Image.new("RGBA", (size, size), (0, 0, 0, 0))
        result.paste(small, (0, 0), m)
        result.save(out / name, optimize=True)

# Store preview (512px round adaptive icon).
size = 512
preview = visible.resize((size, size), Image.Resampling.LANCZOS).convert("RGBA")
mask = Image.new("L", (size * 4, size * 4), 0)
ImageDraw.Draw(mask).ellipse((0, 0, size * 4 - 1, size * 4 - 1), fill=255)
mask = mask.resize((size, size), Image.Resampling.LANCZOS)
rounded = Image.new("RGBA", (size, size), (0, 0, 0, 0))
rounded.paste(preview, (0, 0), mask)
rounded.save(DESIGN / "bayani-icon-512.png", optimize=True)

# A quick visual QA sheet on a neutral launcher-like background.
sheet = Image.new("RGBA", (1180, 520), (34, 32, 31, 255))
sheet.alpha_composite(rounded, (34, 4))
m2 = Image.new("L", (size * 4, size * 4), 0)
ImageDraw.Draw(m2).rounded_rectangle((0, 0, size * 4 - 1, size * 4 - 1), radius=round(size * 4 * 0.22), fill=255)
m2 = m2.resize((size, size), Image.Resampling.LANCZOS)
sq = Image.new("RGBA", (size, size), (0, 0, 0, 0))
sq.paste(preview, (0, 0), m2)
sheet.alpha_composite(sq.resize((420, 420), Image.Resampling.LANCZOS), (590, 50))
for i, s in enumerate((96, 72, 48)):
    t = rounded.resize((s, s), Image.Resampling.LANCZOS)
    sheet.alpha_composite(t, (600 + i * 130, 512 - s))
sheet.save(DESIGN / "bayani-icon-preview.png", optimize=True)
print("Launcher icons regenerated from", SRC)
