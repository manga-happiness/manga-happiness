package app.mangahappiness.application.services

import app.mangahappiness.application.FileFailure
import app.mangahappiness.application.ImageEngineFailure
import app.mangahappiness.application.models.ImageProbe
import app.mangahappiness.application.models.ImageWriteReason
import app.mangahappiness.application.models.ImageWriteResult
import app.mangahappiness.application.ports.ImageEngine
import app.mangahappiness.application.ports.ImageInspector
import app.mangahappiness.domain.models.image.ImageConversionTarget
import app.mangahappiness.domain.models.image.ImageEncoding
import app.mangahappiness.domain.models.image.ImageFormat
import app.mangahappiness.domain.services.ImageEncodingBusinessService
import java.nio.file.Files
import java.nio.file.Path

/**
 * The only routine that writes a whole image in the encoding [ImageEncodingBusinessService.writeAs]
 * decides for it, shared by the maintenance conversion and by chapters converted while they are
 * saved.
 *
 * Invariants:
 * - The image is identified by its header, never by its name; a file whose header announces no
 *   supported format fails with [ImageEngineFailure.UNSUPPORTED_FORMAT].
 * - The engine is asked nothing about an image the rule keeps whatever its animation and size
 *   ([ImageEncoding.Keep] target, a format outside the target's sources, already in the target
 *   format, animated by its header). Animation and size come from the header and, only when it
 *   cannot tell, from one [ImageEngine.probe].
 * - A written image goes only to `<scratch>/<stem>.<extension>` and is checked by its header: the
 *   format written and, but for AVIF (whose header size is before the rotation the engine applies),
 *   the original's width and height; anything else is [ImageEngineFailure.INVALID_ANSWER], and the
 *   rejected file stays in the scratch folder, which belongs to the caller. The source is never
 *   changed.
 * - A cancellation of the engine is `FileFailure("CANCELLED")`; every other engine failure is
 *   thrown as it is.
 */
class ImageEncodingWriter(
    private val engine: ImageEngine,
    private val inspector: ImageInspector,
) {
    /**
     * Writes [input] for [target] into [scratch] as `[stem].<extension>`, or keeps it; [cancelled]
     * stops the engine.
     */
    fun write(
        input: Path,
        scratch: Path,
        stem: String,
        target: ImageConversionTarget,
        cancelled: () -> Boolean,
    ): ImageWriteResult {
        val header = inspector.inspect(input) ?: throw ImageEngineFailure(ImageEngineFailure.UNSUPPORTED_FORMAT)
        // Kept whatever the animation and size (see writeAs): settled without asking the engine.
        if (ImageEncodingBusinessService.writeAs(header.format, header.animated ?: false, 1, 1, target) == ImageEncoding.Keep) {
            return ImageWriteResult.Kept
        }
        var probe: ImageProbe? = null

        fun probe(): ImageProbe = probe ?: engine.probe(input).also { probe = it }
        val animated = header.animated ?: probe().animated
        val width = header.width ?: probe().width
        val height = header.height ?: probe().height
        val encoding = ImageEncodingBusinessService.writeAs(header.format, animated, width, height, target)
        val format = encoding.format ?: return ImageWriteResult.Kept
        val destination = scratch.resolve("$stem.${format.extension}")
        try {
            engine.render(input, destination, null, encoding, cancelled)
        } catch (failure: ImageEngineFailure) {
            if (failure.code == ImageEngineFailure.CANCELLED) throw FileFailure(CANCELLED)
            throw failure
        }
        val written = inspector.inspect(destination)
        // An AVIF's header size is before its rotation, which the engine applies; any other keeps its size.
        val sized =
            header.format == ImageFormat.AVIF || header.width == null || (written?.width == header.width && written.height == header.height)
        if (written?.format != format || !sized) throw ImageEngineFailure(ImageEngineFailure.INVALID_ANSWER)
        val reason = if (format == target.encoding.format) ImageWriteReason.TARGET else ImageWriteReason.JPEG_BY_SIZE
        return ImageWriteResult.Written(destination, format, reason, Files.size(destination))
    }

    private companion object {
        const val CANCELLED = "CANCELLED"
    }
}
