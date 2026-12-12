package app.mangahappiness.application.models

import app.mangahappiness.domain.models.image.ImageFormat

/**
 * What an image header tells: its real [format], its [width] and [height] when the header has them,
 * and [animated] when the headers settle it (a JPEG never is; a PNG is when it declares an animation,
 * a WebP when its extended header does, a GIF when it holds a second frame); null means only the
 * image engine can tell (an AVIF, or a GIF or PNG whose answer lies beyond the bounded walk).
 */
data class ImageInspection(
    val format: ImageFormat,
    val width: Int?,
    val height: Int?,
    val animated: Boolean?,
)
