package app.mangahappiness.application.models

import app.mangahappiness.domain.models.image.ImageOrigin

/** An image the real-time conversion serves, converted or as it is; its kind is its [ImageOrigin]. */
sealed interface RealTimeImageSource {
    val origin: ImageOrigin

    /**
     * A stored image of a downloaded chapter: [image] is its entry in the output's manifest (type,
     * size and checksum, which decide the encoding without reading it), and [open] opens its verified
     * bytes, or answers null once they no longer validate. [open] may be called more than once (the
     * header, the copy, the original after a failure); the conversion closes every content it opens.
     */
    class Downloaded(
        val image: OutputImage,
        val open: () -> ReaderImageContent?,
    ) : RealTimeImageSource {
        override val origin: ImageOrigin get() = ImageOrigin.DOWNLOADED
    }

    /**
     * An image read online, as the runner streams it: [content], already checked by the caller to be
     * an image and not a challenge page, read at most once and closed (or cancelled) by the
     * conversion; [key] names it, such as its reading and index, for the deduplication of warnings.
     */
    class Online(
        val content: ReaderImageContent,
        val key: String,
    ) : RealTimeImageSource {
        override val origin: ImageOrigin get() = ImageOrigin.ONLINE
    }
}
