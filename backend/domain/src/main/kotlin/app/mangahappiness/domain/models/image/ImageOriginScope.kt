package app.mangahappiness.domain.models.image

/** The image origins a real-time conversion rule covers: every one, or only one of them. */
enum class ImageOriginScope(
    val origins: Set<ImageOrigin>,
) {
    ALL(ImageOrigin.entries.toSet()),
    DOWNLOADED_ONLY(setOf(ImageOrigin.DOWNLOADED)),
    ONLINE_ONLY(setOf(ImageOrigin.ONLINE)),
    ;

    fun covers(origin: ImageOrigin): Boolean = origin in origins
}
