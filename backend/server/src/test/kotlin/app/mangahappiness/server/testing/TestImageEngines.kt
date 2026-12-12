package app.mangahappiness.server.testing

import app.mangahappiness.application.ImageEngineFailure
import app.mangahappiness.application.models.ImageProbe
import app.mangahappiness.application.models.ImageRegion
import app.mangahappiness.application.ports.ImageEngine
import app.mangahappiness.domain.models.image.ImageEncoding
import app.mangahappiness.infrastructure.storage.HeaderImageInspector
import app.mangahappiness.server.composition.ImageEngineSetup
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.atomic.AtomicInteger

/**
 * The image engine of server tests, which run without libvips: nothing to check at startup, and every
 * call fails as an unavailable engine would (a tall page is then kept whole, with a warning). The
 * engine itself is tested against libvips in the infrastructure module.
 */
internal object TestImageEngines {
    val withoutLibvips: (Path) -> ImageEngineSetup = { ImageEngineSetup(Unavailable, verify = {}) }

    /** The composition of [engine], with nothing to check at startup. */
    fun using(engine: ImageEngine): (Path) -> ImageEngineSetup = { ImageEngineSetup(engine, verify = {}) }

    /**
     * An engine without libvips for the image conversion: [probe] reads the header (one frame) and
     * [render] writes a header-only JPEG or WebP, or a black PNG, of the source's size. [beforeRender] sees each render
     * (numbered from 1) with its cancellation, and may wait on it or throw to fail it.
     */
    class HeaderOnly(
        private val beforeRender: (call: Int, cancelled: () -> Boolean) -> Unit = { _, _ -> },
    ) : ImageEngine {
        private val inspector = HeaderImageInspector()
        private val calls = AtomicInteger()

        /** How many renders were asked. */
        val renders: Int get() = calls.get()

        override fun probe(file: Path): ImageProbe {
            val header = inspector.inspect(file) ?: throw ImageEngineFailure(ImageEngineFailure.UNSUPPORTED_FORMAT)
            return ImageProbe(header.format, header.width ?: 1, header.height ?: 1, 1)
        }

        override fun render(
            source: Path,
            destination: Path,
            region: ImageRegion?,
            encoding: ImageEncoding,
            cancelled: () -> Boolean,
        ) {
            beforeRender(calls.incrementAndGet(), cancelled)
            if (cancelled()) throw ImageEngineFailure(ImageEngineFailure.CANCELLED)
            val header = inspector.inspect(source) ?: throw ImageEngineFailure(ImageEngineFailure.FAILED)
            val width = header.width ?: throw ImageEngineFailure(ImageEngineFailure.FAILED)
            val height = header.height ?: throw ImageEngineFailure(ImageEngineFailure.FAILED)
            val image =
                when (encoding) {
                    is ImageEncoding.Jpeg -> TestImages.jpegHeader(width, height)
                    is ImageEncoding.Webp -> TestImages.webpHeader(width, height)
                    ImageEncoding.Png -> TestImages.png(width, height)
                    ImageEncoding.Keep -> throw ImageEngineFailure(ImageEngineFailure.FAILED)
                }
            Files.write(destination, image)
        }
    }

    private object Unavailable : ImageEngine {
        override fun probe(file: Path): ImageProbe = throw ImageEngineFailure(ImageEngineFailure.UNAVAILABLE)

        override fun render(
            source: Path,
            destination: Path,
            region: ImageRegion?,
            encoding: ImageEncoding,
            cancelled: () -> Boolean,
        ) = throw ImageEngineFailure(ImageEngineFailure.UNAVAILABLE)
    }
}
