# Header fixtures

Tiny original images (solid 37×23 colours) for the header parsers of `ImageHeaders`,
generated once by `generate.py` with Pillow. They contain no downloaded manga artwork.
Tests consume the checked-in bytes and do not require Python, Pillow, ImageIO or network.

| File              | Variant                                                     |
| ----------------- | ----------------------------------------------------------- |
| `baseline.jpg`    | Baseline JPEG (SOF0) with an Exif APP1 segment before it    |
| `progressive.jpg` | Progressive JPEG (SOF2)                                     |
| `markers.jpg`     | `baseline.jpg` with a TEM marker and fill bytes before SOF0 |
| `image.png`       | PNG (IHDR)                                                  |
| `image.gif`       | GIF89a (logical screen descriptor)                          |
| `lossy.webp`      | Simple lossy WebP (`VP8 `)                                  |
| `lossless.webp`   | Simple lossless WebP (`VP8L`)                               |
| `extended.webp`   | Extended WebP (`VP8X`) with alpha                           |
| `image.avif`      | AVIF (`ispe`)                                               |
