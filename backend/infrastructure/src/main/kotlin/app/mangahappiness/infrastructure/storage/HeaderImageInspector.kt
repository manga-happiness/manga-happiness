package app.mangahappiness.infrastructure.storage

import app.mangahappiness.application.models.ImageInspection
import app.mangahappiness.application.ports.ImageInspector
import app.mangahappiness.domain.models.image.ImageFormat
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.Path

/**
 * [ImageInspector] over the header parsers: the format and size from the first
 * [ImageHeaders.HEADER_LIMIT] bytes, and the animation from [ImageAnimation] (a PNG's chunk headers, a
 * WebP's extended header, a GIF's block headers, within [ImageAnimation.WALK_LIMIT] bytes). A JPEG is
 * never animated; an AVIF is left to the image engine. A file is read as the stream of its bytes, so
 * both inspections always agree.
 */
class HeaderImageInspector : ImageInspector {
    override fun inspect(file: Path): ImageInspection? = Files.newInputStream(file).use(::inspect)

    override fun inspect(input: InputStream): ImageInspection? {
        val head = input.readNBytes(ImageHeaders.HEADER_LIMIT)
        val format = ImageHeaders.detect(head)?.let(ImageFormat::ofExtension) ?: return null
        val size = ImageHeaders.dimensions(head)
        val animated =
            when (format) {
                ImageFormat.JPEG -> false
                ImageFormat.PNG -> ImageAnimation.png(head, input.buffered())
                ImageFormat.GIF -> ImageAnimation.gif(head, input.buffered())
                ImageFormat.WEBP -> ImageAnimation.webp(head)
                ImageFormat.AVIF -> null
            }
        return ImageInspection(format, size?.first, size?.second, animated)
    }
}
