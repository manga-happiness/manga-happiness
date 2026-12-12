package app.mangahappiness.application.ports

import app.mangahappiness.application.models.ImageInspection
import java.io.IOException
import java.io.InputStream
import java.nio.file.Path

/**
 * Reads what the header of an image tells, without decoding pixels or starting the image engine: the
 * real format (never the file name or extension), the dimensions and, when the header alone can tell,
 * whether the image is animated. Reads a bounded prefix of the image (and, for the animation, at most
 * a bounded walk over its chunk or block headers). A file and a stream of the same bytes tell the
 * same.
 */
interface ImageInspector {
    /** What [file]'s header tells, or null when it announces no supported image format. */
    fun inspect(file: Path): ImageInspection?

    /**
     * What the header at the start of [input] tells (such as an entry of a CBZ, which has no file of
     * its own), or null when it announces no supported image format. Reads a bounded number of bytes
     * of [input] and never closes it; a stream cut inside the headers it needs is an [IOException].
     */
    fun inspect(input: InputStream): ImageInspection?
}
