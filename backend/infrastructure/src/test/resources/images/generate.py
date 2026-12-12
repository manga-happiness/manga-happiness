"""Generate original, tiny WebP, GIF and PNG fixtures; no source artwork or remote downloads."""
from pathlib import Path
from PIL import Image

root = Path(__file__).parent
red = Image.new("RGB", (10, 60), "red")
blue = Image.new("RGB", (10, 60), "blue")
red.save(root / "static.webp", lossless=True)
red.save(root / "animated.webp", save_all=True, append_images=[blue],
         duration=100, loop=0, lossless=True)
red.save(root / "animated.gif", save_all=True, append_images=[blue], duration=100, loop=0)
Image.new("RGBA", (8, 24), (0, 0, 0, 0)).save(root / "transparent.png")
# A static RGBA WebP: opaque red on the top half, fully transparent below (the PNG conversion test).
half = Image.new("RGBA", (8, 24), (0, 0, 0, 0))
half.paste(Image.new("RGBA", (8, 12), (255, 0, 0, 255)), (0, 0))
half.save(root / "transparent.webp", lossless=True)
# Tall static pages of three 10x20 bands (red, green, blue) and a two-frame APNG for the split tests.
bands = Image.new("RGB", (10, 60), "red")
bands.paste(Image.new("RGB", (10, 20), "lime"), (0, 20))
bands.paste(Image.new("RGB", (10, 20), "blue"), (0, 40))
bands.save(root / "tall.avif", quality=90)
bands.save(root / "tall.gif")
red.save(root / "animated.png", save_all=True, append_images=[blue], duration=100, loop=0)
