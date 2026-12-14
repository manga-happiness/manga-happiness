package app.mangahappiness.application.ports

import app.mangahappiness.application.ImageEngineFailure
import app.mangahappiness.application.models.ImageProbe
import app.mangahappiness.application.models.ImageRegion
import app.mangahappiness.domain.models.image.ImageEncoding
import java.nio.file.Path

/**
 * The only image transformer: an external engine reads and writes the files, the JVM never decodes
 * pixels. Calls are synchronous, one image at a time; a failure is an
 * [app.mangahappiness.application.ImageEngineFailure].
 */
interface ImageEngine {
    /** Format (from the file's header), dimensions and page count of [file]. */
    fun probe(file: Path): ImageProbe

    /** Inspects [source] and starts a cancellable session writing only within [staging]. */
    fun openSplit(
        source: Path,
        staging: Path,
        cancelled: () -> Boolean,
    ): ImageSplitSession = throw ImageEngineFailure(ImageEngineFailure.UNAVAILABLE)

    /**
     * Writes [source], or only its [region] when given, to [destination] with [encoding] (never
     * [ImageEncoding.Keep]; [destination] carries that format's extension). A failure, a timeout or
     * [cancelled] answering true stops the engine and removes the incomplete [destination]; the
     * source is never changed.
     */
    fun render(
        source: Path,
        destination: Path,
        region: ImageRegion?,
        encoding: ImageEncoding,
        cancelled: () -> Boolean,
    )
}
