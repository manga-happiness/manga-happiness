package app.mangahappiness.application.models

import app.mangahappiness.domain.models.image.ImageFormat

/** What the image engine reads of an image: its real [format], the size of its first page and its [pages]. */
data class ImageProbe(
    val format: ImageFormat,
    val width: Int,
    val height: Int,
    val pages: Int,
) {
    /** More than one page: an animated GIF or WebP. */
    val animated: Boolean get() = pages > 1
}
