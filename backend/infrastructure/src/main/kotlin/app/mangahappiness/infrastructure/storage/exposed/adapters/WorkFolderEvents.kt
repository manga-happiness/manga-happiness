package app.mangahappiness.infrastructure.storage.exposed.adapters

import app.mangahappiness.infrastructure.storage.exposed.BusinessDatabase

/** Tells the work folders, after a commit, that it left downloaded chapters waiting for their folder. */
internal class WorkFolderEvents(
    private val db: BusinessDatabase,
) {
    @Volatile
    private var listener: () -> Unit = {}

    fun listen(listener: () -> Unit) {
        this.listener = listener
    }

    /** Calls the listener once the caller's transaction commits. */
    fun waiting() = db.afterCommit(this) { listener() }
}
