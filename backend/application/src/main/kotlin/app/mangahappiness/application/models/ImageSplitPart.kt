package app.mangahappiness.application.models

import app.mangahappiness.domain.models.image.ImageEncoding
import java.util.Locale

data class ImageSplitPart(
    val height: Int,
    val encoding: ImageEncoding,
) {
    fun stagingName(index: Int): String = "part-%05d.%s".format(Locale.ROOT, index + 1, checkNotNull(encoding.format).extension)
}
