package app.mangahappiness.infrastructure.storage

import app.mangahappiness.application.FileFailure
import app.mangahappiness.application.ImageEngineFailure
import app.mangahappiness.application.models.ImageRegion
import app.mangahappiness.application.ports.ImageEngine
import app.mangahappiness.domain.models.download.OutputOptions
import app.mangahappiness.domain.models.image.ImageEncoding
import app.mangahappiness.domain.models.image.ImageFormat
import app.mangahappiness.domain.models.image.ImageGeometry
import app.mangahappiness.domain.models.image.SplitPlan
import app.mangahappiness.domain.services.ImageEncodingBusinessService
import org.slf4j.LoggerFactory
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path

/**
 * The files one received page became, with an optional [warning] code: the page copied as it was
 * received or the [split] parts the engine cut from it. [whole] marks a page copied whole without a
 * warning (short, splitting disabled or animated), the only kind a whole-image conversion may write
 * again; a page kept whole by a fallback or a limit stays as it was received.
 */
data class TransformedPage(
    val files: List<Path>,
    val warning: String? = null,
    val whole: Boolean = false,
    val split: Boolean = false,
)

/**
 * Splits tall static pages into parts through the [engine], the only image transformer: the JVM reads
 * headers only and never decodes or writes pixels. The real format comes from the header; a page the
 * split plan keeps whole is copied without calling the engine.
 *
 * Each part is written in [ImageEncodingBusinessService.partEncoding] of the page's real format and
 * the job's [OutputOptions.imageTarget] (JPEG 100 without a conversion or for a page whose format is
 * outside the job's filter) and checked by its header (format and size). When a part fails in an encoding that is not JPEG, the page's parts are removed and all
 * of them are written again in [ImageEncodingBusinessService.jpegFallback], with the warning
 * [JPEG_FALLBACK]; when the JPEG parts fail too, or the failed part already was JPEG, the original
 * page is kept whole with [PROCESSING_FALLBACK] and nothing is cut here. A cancellation always
 * interrupts, without a fallback, and removes the incomplete parts. Callers process one page at a
 * time.
 */
class ImageTransformer(
    private val engine: ImageEngine,
) {
    fun transform(
        source: Path,
        destination: Path,
        pageIndex: Int,
        options: OutputOptions,
        cancelled: () -> Boolean,
    ): TransformedPage {
        Files.createDirectories(destination)
        val prefix = "%06d".format(pageIndex + 1)

        fun preserve(warning: String? = null): TransformedPage {
            checkCancellation(cancelled)
            val original = destination.resolve("${prefix}__000001.${source.fileName.toString().substringAfterLast('.')}")
            Files.copy(source, original)
            return TransformedPage(listOf(original), warning, whole = warning == null)
        }
        if (!options.splitTallImages) return preserve()
        val plan: SplitPlan
        val format: ImageFormat
        try {
            val head = Files.newInputStream(source).use { it.readNBytes(ImageHeaders.HEADER_LIMIT) }
            format = ImageHeaders.detect(head)?.let(ImageFormat::ofExtension) ?: return preserve("UNSUPPORTED_IMAGE_FORMAT")
            val target = options.splitTargetHeightPx
            // A page the header already shows to be short enough stays whole without starting the engine.
            val header = ImageHeaders.dimensions(head)
            if (header != null && !ImageGeometry.plan(header.first, header.second, target).split) return preserve()
            checkCancellation(cancelled)
            val probe = engine.probe(source)
            // libvips reads an APNG as one frame: its animation control chunk tells it apart.
            if (probe.animated || (format == ImageFormat.PNG && PngAnimation.declared(source))) return preserve()
            plan = ImageGeometry.plan(probe.width, probe.height, target)
        } catch (failure: Exception) {
            return fallback(failure, ::preserve)
        }
        if (!plan.split) return preserve()
        if (plan.parts > PART_LIMIT) return preserve("IMAGE_PROCESSING_LIMIT")
        val target = options.imageTarget
        val first = Cut(source, destination, prefix, plan, cancelled)
        try {
            first.write { width, height -> ImageEncodingBusinessService.partEncoding(format, target, width, height) }
            return TransformedPage(first.written, split = true)
        } catch (failure: Exception) {
            first.discard()
            if (failure.cancellation()) throw failure
            val failed = first.failedEncoding
            // Only a part that failed in another format than JPEG gets a second chance, as JPEG.
            if (failed == null || failed is ImageEncoding.Jpeg) return fallback(failure, ::preserve)
            debug("Image split in {} failed; its parts are written as JPEG ({})", failed, failure)
        }
        val jpeg = Cut(source, destination, prefix, plan, cancelled)
        try {
            val fallback = ImageEncodingBusinessService.jpegFallback(target.encoding)
            jpeg.write { _, _ -> fallback }
            return TransformedPage(jpeg.written, JPEG_FALLBACK, split = true)
        } catch (failure: Exception) {
            jpeg.discard()
            return fallback(failure, ::preserve)
        }
    }

    /** Keeps the original page whole with [PROCESSING_FALLBACK] after [failure], unless it is a cancellation. */
    private fun fallback(
        failure: Exception,
        preserve: (String?) -> TransformedPage,
    ): TransformedPage {
        if (failure.cancellation()) throw failure
        debug("Image transformation kept the original ({})", null, failure)
        return preserve(PROCESSING_FALLBACK)
    }

    /** The parts of one attempt to cut a page, each in the encoding chosen for its size. */
    private inner class Cut(
        private val source: Path,
        private val destination: Path,
        private val prefix: String,
        private val plan: SplitPlan,
        private val cancelled: () -> Boolean,
    ) {
        val written = mutableListOf<Path>()

        /** The encoding of the part that failed, when a part failed. */
        var failedEncoding: ImageEncoding? = null
            private set

        fun write(encodingOf: (width: Int, height: Int) -> ImageEncoding) {
            for (index in 0 until plan.parts) {
                checkCancellation(cancelled)
                val slice = plan.slice(index)
                val encoding = encodingOf(plan.width, slice.height)
                val format = checkNotNull(encoding.format)
                val part = destination.resolve("${prefix}__${"%06d".format(index + 1)}.${format.extension}")
                written.add(part)
                failedEncoding = encoding
                try {
                    engine.render(source, part, ImageRegion(0, slice.top, plan.width, slice.height), encoding, cancelled)
                } catch (failure: ImageEngineFailure) {
                    if (failure.code == ImageEngineFailure.CANCELLED) throw FileFailure("CANCELLED")
                    throw failure
                }
                val partHead = Files.newInputStream(part).use { it.readNBytes(ImageHeaders.HEADER_LIMIT) }
                if (ImageHeaders.detect(partHead) != format.extension ||
                    ImageHeaders.dimensions(partHead) != (plan.width to slice.height)
                ) {
                    throw IOException("Invalid part")
                }
                failedEncoding = null
            }
        }

        fun discard() = written.forEach(Files::deleteIfExists)
    }

    private fun debug(
        message: String,
        encoding: ImageEncoding?,
        failure: Exception,
    ) {
        if (!imageProcessingLog.isDebugEnabled) return
        val reason = (failure as? ImageEngineFailure)?.code ?: failure.javaClass.name
        if (encoding == null) imageProcessingLog.debug(message, reason) else imageProcessingLog.debug(message, encoding.format, reason)
    }

    companion object {
        /** A page kept whole and original after its split failed. */
        const val PROCESSING_FALLBACK = "IMAGE_PROCESSING_FALLBACK"

        /** A page whose parts were written as JPEG because a part could not be written in the target format. */
        const val JPEG_FALLBACK = "IMAGE_CONVERSION_JPEG_FALLBACK"

        /** More parts than this keep the page whole with a warning. */
        private const val PART_LIMIT = 10_000
    }
}

private val imageProcessingLog = LoggerFactory.getLogger(ImageTransformer::class.java)

private fun Exception.cancellation(): Boolean = this is FileFailure && code == "CANCELLED"

private fun checkCancellation(cancelled: () -> Boolean) {
    if (cancelled() || Thread.currentThread().isInterrupted) throw FileFailure("CANCELLED")
}
