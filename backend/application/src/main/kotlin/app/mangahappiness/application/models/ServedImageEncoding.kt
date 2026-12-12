package app.mangahappiness.application.models

import app.mangahappiness.domain.models.image.ImageEncoding
import app.mangahappiness.domain.models.image.ImageFormat

/**
 * How the real-time conversion serves one image: the [contentType] announced for it and the [token]
 * of the encoding it is written in, empty when it is served as stored. The token is what the web
 * reader's ETag (`"<checksum>.<token>"`) and the reading API's version add to a converted image, so
 * nothing changes for an image no rule converts.
 */
data class ServedImageEncoding(
    val contentType: String,
    val token: String,
) {
    /** Whether the image is served in another encoding than the stored one. */
    val converted: Boolean get() = token.isNotEmpty()

    companion object {
        /**
         * The image whose stored type is [storedType] served in [encoding], as decided by
         * `ImageEncodingBusinessService.writeAs`: the stored type and no token for
         * [ImageEncoding.Keep], else the type and the token of [encoding].
         */
        fun of(
            encoding: ImageEncoding,
            storedType: String,
        ): ServedImageEncoding = ServedImageEncoding(encoding.format?.let(::contentType) ?: storedType, token(encoding))

        /** The token of [encoding]: empty for [ImageEncoding.Keep], `jpeg<q>`, `webp<q>` or `png`. */
        fun token(encoding: ImageEncoding): String =
            when (encoding) {
                ImageEncoding.Keep -> ""
                is ImageEncoding.Jpeg -> "jpeg${encoding.quality}"
                is ImageEncoding.Webp -> "webp${encoding.quality}"
                ImageEncoding.Png -> "png"
            }

        /** The content type of an image of [format]. */
        fun contentType(format: ImageFormat): String =
            when (format) {
                ImageFormat.JPEG -> "image/jpeg"
                ImageFormat.PNG -> "image/png"
                ImageFormat.GIF -> "image/gif"
                ImageFormat.WEBP -> "image/webp"
                ImageFormat.AVIF -> "image/avif"
            }

        /** The format of the stored [contentType] (parameters and case ignored), or null for another type. */
        fun format(contentType: String): ImageFormat? {
            val type = contentType.substringBefore(';').trim().lowercase()
            return ImageFormat.entries.firstOrNull { contentType(it) == type }
        }
    }
}
