package app.mangahappiness.infrastructure.storage

import app.mangahappiness.application.ImageEngineFailure
import app.mangahappiness.application.models.ImageProbe
import app.mangahappiness.application.models.ImageRegion
import app.mangahappiness.application.models.ImageSplitPart
import app.mangahappiness.application.ports.ImageEngine
import app.mangahappiness.application.ports.ImageSplitSession
import app.mangahappiness.application.services.ImageEncodingWriter
import app.mangahappiness.domain.models.image.ImageEncoding
import app.mangahappiness.domain.models.image.ImageFormat
import java.nio.file.Files
import java.nio.file.Path
import java.util.Collections

/**
 * An [ImageEngine] without libvips for logic tests: [probe] reads the format and size from the header
 * (with [pages] frames), and [render] writes a header-only JPEG, WebP or PNG (by the encoding) of the
 * region's size, or of the whole source's, which is what the transformer and the conversion check.
 * [beforeRender] sees each render (numbered from 1) and may throw to fail it.
 */
internal class FakeImageEngine(
    private val pages: (Path) -> Int = { 1 },
    private val afterRender: (call: Int, destination: Path) -> Unit = { _, _ -> },
    private val beforeRender: (call: Int, destination: Path) -> Unit = { _, _ -> },
) : ImageEngine {
    val splitSessions = mutableListOf<Path>()

    /** The regions rendered so far, in order. */
    val renders: MutableList<ImageRegion?> = Collections.synchronizedList(mutableListOf())

    /** The encodings rendered so far, in order (one per entry of [renders]). */
    val encodings: MutableList<ImageEncoding> = Collections.synchronizedList(mutableListOf())

    /** The files probed so far, in order. */
    val probes: MutableList<Path> = Collections.synchronizedList(mutableListOf())

    override fun openSplit(
        source: Path,
        staging: Path,
        cancelled: () -> Boolean,
    ): ImageSplitSession {
        splitSessions.add(source)
        val metadata = probe(source)
        return object : ImageSplitSession {
            override val probe = metadata

            override fun write(parts: List<ImageSplitPart>): Int? {
                var top = 0
                for ((index, part) in parts.withIndex()) {
                    val region = ImageRegion(0, top, metadata.width, part.height)
                    try {
                        render(source, staging.resolve(part.stagingName(index)), region, part.encoding, cancelled)
                    } catch (failure: ImageEngineFailure) {
                        if (failure.code != ImageEngineFailure.FAILED) throw failure
                        return index
                    }
                    top += part.height
                }
                return null
            }

            override fun finish() = Unit

            override fun close() = Unit
        }
    }

    override fun probe(file: Path): ImageProbe {
        probes.add(file)
        val head = Files.newInputStream(file).use { it.readNBytes(ImageHeaders.HEADER_LIMIT) }
        val format =
            ImageHeaders.detect(head)?.let(ImageFormat::ofExtension) ?: throw ImageEngineFailure(ImageEngineFailure.UNSUPPORTED_FORMAT)
        val (width, height) = ImageHeaders.dimensions(head) ?: throw ImageEngineFailure(ImageEngineFailure.FAILED)
        return ImageProbe(format, width, height, pages(file))
    }

    override fun render(
        source: Path,
        destination: Path,
        region: ImageRegion?,
        encoding: ImageEncoding,
        cancelled: () -> Boolean,
    ) {
        encodings.add(encoding)
        renders.add(region)
        beforeRender(renders.size, destination)
        if (cancelled()) throw ImageEngineFailure(ImageEngineFailure.CANCELLED)
        val (width, height) =
            region?.let { it.width to it.height }
                ?: Files.newInputStream(source).use { ImageHeaders.dimensions(it) }
                ?: throw ImageEngineFailure(ImageEngineFailure.FAILED)
        val image =
            when (encoding) {
                is ImageEncoding.Jpeg -> TestImages.jpegHeader(width, height)
                is ImageEncoding.Webp -> TestImages.webpHeader(width, height)
                ImageEncoding.Png -> TestImages.pngHeader(width, height)
                ImageEncoding.Keep -> error("the engine never renders Keep")
            }
        Files.write(destination, image)
        afterRender(renders.size, destination)
    }
}

/** An engine whose every call fails as a missing libvips would. */
internal object UnavailableImageEngine : ImageEngine {
    override fun probe(file: Path): ImageProbe = throw ImageEngineFailure(ImageEngineFailure.UNAVAILABLE)

    override fun render(
        source: Path,
        destination: Path,
        region: ImageRegion?,
        encoding: ImageEncoding,
        cancelled: () -> Boolean,
    ) = throw ImageEngineFailure(ImageEngineFailure.UNAVAILABLE)
}

/** The transformer of processing tests: splits through a [FakeImageEngine] unless another engine is given. */
internal fun testTransformer(engine: ImageEngine = FakeImageEngine()) = ImageTransformer(engine)

/** The image writer of processing tests: converts through a [FakeImageEngine] unless another engine is given. */
internal fun testWriter(engine: ImageEngine = FakeImageEngine()) = ImageEncodingWriter(engine, HeaderImageInspector())
