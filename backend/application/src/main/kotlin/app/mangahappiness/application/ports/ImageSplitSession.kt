package app.mangahappiness.application.ports

import app.mangahappiness.application.models.ImageProbe
import app.mangahappiness.application.models.ImageSplitPart

/** The inspection, writes and optional JPEG recovery of one page share its native process. */
interface ImageSplitSession : AutoCloseable {
    val probe: ImageProbe

    /** Writes the plan to staging or returns the zero-based index of a recoverable write error. */
    fun write(parts: List<ImageSplitPart>): Int?

    /** Ends the process and checks its exit before the caller publishes any parts. */
    fun finish()
}
