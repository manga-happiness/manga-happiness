# libvips startup check

One-pixel original images (a solid colour; the PNG is half transparent) that
`VipsImageEngine.verify()` converts to JPEG and WebP before the backend serves
requests. They contain no downloaded manga artwork and were generated once with
Pillow:

```python
from PIL import Image

pixel = Image.new("RGB", (1, 1), (200, 40, 40))
pixel.save("pixel.jpg", quality=80)
Image.new("RGBA", (1, 1), (40, 40, 200, 128)).save("pixel.png")
pixel.save("pixel.gif")
pixel.save("pixel.webp", quality=80)
pixel.save("pixel.avif", quality=80)
```
