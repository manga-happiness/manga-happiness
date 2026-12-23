package app.mangahappiness.application.models

import app.mangahappiness.domain.models.download.WorkFolder

/**
 * The folder an output is about to be saved in. Until it is closed, which must happen only after the
 * downloaded chapter is registered (or the output given up), the folder is not renamed.
 */
class WorkFolderPlacement(
    val folder: WorkFolder,
    private val release: () -> Unit,
) : AutoCloseable {
    private var closed = false

    @Synchronized
    override fun close() {
        if (closed) return
        closed = true
        release()
    }
}
