package app.mangahappiness.domain.models.image

/**
 * Who asks for a chapter image, as the real-time conversion rules name it, with the [origins] it can
 * ask for: the reading API and OPDS serve only downloaded chapters, so they never ask for an online image. A
 * consumer added later is never covered by a saved rule until an administrator marks it there.
 */
enum class ImageConsumer(
    val origins: Set<ImageOrigin>,
) {
    WEB_READER(setOf(ImageOrigin.DOWNLOADED, ImageOrigin.ONLINE)),
    READING_API(setOf(ImageOrigin.DOWNLOADED)),
    OPDS(setOf(ImageOrigin.DOWNLOADED)),
}
