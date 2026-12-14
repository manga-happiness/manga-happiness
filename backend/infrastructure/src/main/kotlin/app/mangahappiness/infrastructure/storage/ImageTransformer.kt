package app.mangahappiness.infrastructure.storage

import app.mangahappiness.application.FileFailure
import app.mangahappiness.application.ImageEngineFailure
import app.mangahappiness.application.models.ImageSplitPart
import app.mangahappiness.application.ports.ImageEngine
import app.mangahappiness.application.ports.ImageSplitSession
import app.mangahappiness.domain.models.download.OutputOptions
import app.mangahappiness.domain.models.image.ImageEncoding
import app.mangahappiness.domain.models.image.ImageFormat
import app.mangahappiness.domain.models.image.ImageGeometry
import app.mangahappiness.domain.services.ImageEncodingBusinessService
import org.slf4j.LoggerFactory
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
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
        val promoted = mutableListOf<Path>()
        return try {
            val head = Files.newInputStream(source).use { it.readNBytes(ImageHeaders.HEADER_LIMIT) }
            val format = ImageHeaders.detect(head)?.let(ImageFormat::ofExtension) ?: return preserve("UNSUPPORTED_IMAGE_FORMAT")
            val target = options.splitTargetHeightPx
            // A page the header already shows to be short enough stays whole without starting the engine.
            val header = ImageHeaders.dimensions(head)
            if (header != null && !ImageGeometry.plan(header.first, header.second, target).split) return preserve()
            checkCancellation(cancelled)
            val staging = Files.createTempDirectory(destination, ".split-")
            try {
                var warning: String? = null
                val parts =
                    engine.openSplit(source, staging, cancelled).use { session ->
                        val probe = session.probe
                        val animated = probe.animated || (format == ImageFormat.PNG && PngAnimation.declared(source))
                        val plan = ImageGeometry.plan(probe.width, probe.height, target, animated = animated)
                        if (!plan.split || plan.parts > PART_LIMIT) {
                            session.finish()
                            return preserve(if (plan.parts > PART_LIMIT) "IMAGE_PROCESSING_LIMIT" else null)
                        }
                        val wanted =
                            List(plan.parts) { index ->
                                val height = plan.slice(index).height
                                val encoding = ImageEncodingBusinessService.partEncoding(format, options.imageTarget, plan.width, height)
                                ImageSplitPart(height, encoding)
                            }
                        val failed = write(session, staging, wanted, plan.width, cancelled)
                        val accepted =
                            if (failed == null) {
                                wanted
                            } else {
                                if (wanted[failed].encoding is ImageEncoding.Jpeg) throw ImageEngineFailure(ImageEngineFailure.FAILED)
                                wanted.forEachIndexed { index, part -> Files.deleteIfExists(staging.resolve(part.stagingName(index))) }
                                val jpeg = ImageEncodingBusinessService.jpegFallback(options.imageTarget.encoding)
                                val recovery = wanted.map { it.copy(encoding = jpeg) }
                                if (write(session, staging, recovery, plan.width, cancelled) != null) {
                                    throw ImageEngineFailure(ImageEngineFailure.FAILED)
                                }
                                warning = JPEG_FALLBACK
                                recovery
                            }
                        session.finish()
                        accepted
                    }
                for ((index, part) in parts.withIndex()) {
                    checkCancellation(cancelled)
                    val extension = checkNotNull(part.encoding.format).extension
                    val file = destination.resolve("${prefix}__${"%06d".format(index + 1)}.$extension")
                    Files.move(staging.resolve(part.stagingName(index)), file)
                    promoted.add(file)
                }
                TransformedPage(promoted, warning, split = true)
            } finally {
                Files.list(staging).use { files -> files.forEach(Files::deleteIfExists) }
                Files.deleteIfExists(staging)
            }
        } catch (failure: Exception) {
            promoted.forEach(Files::deleteIfExists)
            if (failure.cancellation()) throw failure
            if (failure is ImageEngineFailure && failure.code == ImageEngineFailure.CANCELLED) throw FileFailure("CANCELLED")
            debug(failure)
            preserve(PROCESSING_FALLBACK)
        }
    }

    private fun write(
        session: ImageSplitSession,
        staging: Path,
        parts: List<ImageSplitPart>,
        width: Int,
        cancelled: () -> Boolean,
    ): Int? {
        session.write(parts)?.let { return it }
        for ((index, part) in parts.withIndex()) {
            checkCancellation(cancelled)
            val file = staging.resolve(part.stagingName(index))
            if (!Files.isRegularFile(file, NOFOLLOW_LINKS)) return index
            val head =
                try {
                    Files.newInputStream(file).use { it.readNBytes(ImageHeaders.HEADER_LIMIT) }
                } catch (_: IOException) {
                    return index
                }
            if (ImageHeaders.detect(head) != part.encoding.format?.extension || ImageHeaders.dimensions(head) != (width to part.height)) {
                return index
            }
        }
        return null
    }

    private fun debug(failure: Exception) {
        if (!imageProcessingLog.isDebugEnabled) return
        val reason = (failure as? ImageEngineFailure)?.code ?: failure.javaClass.name
        imageProcessingLog.debug("Image transformation kept the original ({})", reason)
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
