package app.mangahappiness.application.ports

import java.io.IOException
import java.nio.file.Path

/**
 * The backend's own folder of real-time conversion files: the copy of an image being converted and
 * what the image engine writes next to it. It is never the library, the runtime volume or SQLite;
 * it is cleared when the backend starts, and a file in it belongs to one request only.
 */
interface RealTimeConversionFiles {
    /**
     * Creates a new empty file `<stem>.<extension>` with a new random stem, private to the backend;
     * the image engine writes next to it, in its parent folder, under names that start with
     * `<stem>-`. Throws [IOException] when the folder cannot take it.
     */
    fun create(extension: String): Path

    /**
     * Deletes [file], created by [create], and every file of the folder named after its stem, never
     * following links; what cannot be deleted now goes at the next startup.
     */
    fun discard(file: Path)
}
