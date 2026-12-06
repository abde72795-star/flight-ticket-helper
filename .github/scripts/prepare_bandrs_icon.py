from pathlib import Path
from PIL import Image, ImageDraw, ImageOps

ROOT = Path(__file__).resolve().parents[2]
SOURCE = ROOT / "1796066198807.jpg"
OUTPUT = ROOT / "app/src/main/res/drawable-nodpi/bandrs_icon.png"

if not SOURCE.is_file():
    raise SystemExit(f"Missing exact user icon source: {SOURCE}")

image = ImageOps.exif_transpose(Image.open(SOURCE)).convert("RGB")
gray = ImageOps.grayscale(image)
mask = gray.point(lambda value: 255 if value < 96 else 0)
bounds = mask.getbbox()
if bounds is None:
    raise SystemExit("Could not locate the dark rounded-square icon in the supplied image.")

left, top, right, bottom = bounds
width, height = right - left, bottom - top
if min(width, height) < min(image.size) * 0.25:
    raise SystemExit(f"Detected icon region is unexpectedly small: {bounds}")
if max(width, height) / min(width, height) > 1.12:
    raise SystemExit(f"Detected icon region is not close to square: {bounds}")

side = min(width, height)
center_x = (left + right) / 2
center_y = (top + bottom) / 2
pad = round(side * 0.004)
half = side / 2 + pad
left = max(0, round(center_x - half))
top = max(0, round(center_y - half))
right = min(image.width, round(center_x + half))
bottom = min(image.height, round(center_y + half))

crop = image.crop((left, top, right, bottom))
side = min(crop.size)
x = (crop.width - side) // 2
y = (crop.height - side) // 2
crop = crop.crop((x, y, x + side, y + side)).resize((512, 512), Image.Resampling.LANCZOS).convert("RGBA")

# Remove the white canvas outside the rounded-square artwork. Render the mask at 4x
# and downsample it so the alpha edge stays smooth instead of leaving a white fringe.
scale = 4
large = Image.new("L", (512 * scale, 512 * scale), 0)
draw = ImageDraw.Draw(large)
draw.rounded_rectangle(
    (0, 0, 512 * scale - 1, 512 * scale - 1),
    radius=round(512 * scale * 0.235),
    fill=255,
)
alpha = large.resize((512, 512), Image.Resampling.LANCZOS)
crop.putalpha(alpha)

OUTPUT.parent.mkdir(parents=True, exist_ok=True)
crop.save(OUTPUT, format="PNG", optimize=True)
print(f"Prepared clean rounded icon from {SOURCE.name}: crop={(left, top, right, bottom)}, output={OUTPUT}")
