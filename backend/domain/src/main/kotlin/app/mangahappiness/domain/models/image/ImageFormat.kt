package app.mangahappiness.domain.models.image

/** An image format the platform stores, named by the extension its output files use. */
enum class ImageFormat(
    val extension: String,
) {
    JPEG("jpg"),
    PNG("png"),
    GIF("gif"),
    WEBP("webp"),
    AVIF("avif"),
    ;

    companion object {
        /** The format whose files use [extension] (`jpeg` included), or null for any other. */
        fun ofExtension(extension: String): ImageFormat? =
            when (val lower = extension.lowercase()) {
                "jpeg" -> JPEG
                else -> entries.firstOrNull { it.extension == lower }
            }
    }
}
