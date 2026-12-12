"""Generate the tiny, original header fixtures (37x23 solid colours); no source artwork or downloads."""
from io import BytesIO
from pathlib import Path

from PIL import Image

root = Path(__file__).parent
size = (37, 23)
rgb = Image.new("RGB", size, (200, 40, 40))
rgba = Image.new("RGBA", size, (40, 40, 200, 128))


def save(name, image, **options):
    image.save(root / name, **options)


exif = Image.Exif()
exif[0x010E] = "header fixture"
save("baseline.jpg", rgb, quality=80, exif=exif.tobytes())
save("progressive.jpg", rgb, quality=80, progressive=True)

# Fill bytes and a standalone TEM marker before the frame header, as the JPEG syntax allows.
baseline = (root / "baseline.jpg").read_bytes()
frame = baseline.index(b"\xff\xc0")
(root / "markers.jpg").write_bytes(baseline[:frame] + b"\xff\x01\xff\xff\xff" + baseline[frame:])

save("image.png", rgb)
save("image.gif", rgb)
save("lossy.webp", rgb, quality=80)
save("lossless.webp", rgb, lossless=True)
save("extended.webp", rgba, quality=80)
save("image.avif", rgb, quality=80)
