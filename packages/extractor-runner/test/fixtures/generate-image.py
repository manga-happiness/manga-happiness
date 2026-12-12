"""Original image used by the controlled Compose test; no manga artwork."""
from pathlib import Path
from PIL import Image, ImageDraw

image = Image.new("RGB", (20, 120), "white")
draw = ImageDraw.Draw(image)
for index, color in enumerate(["red", "green", "blue"]):
    draw.rectangle((0, index * 40, 19, index * 40 + 39), fill=color)
image.save(Path(__file__).with_name("tall.png"))
