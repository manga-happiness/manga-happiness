package app.mangahappiness.infrastructure.storage.exposed.adapters

import app.mangahappiness.infrastructure.storage.exposed.BusinessDatabase
import java.util.concurrent.atomic.AtomicLong

/** Revision of the work folders, advanced after a commit that asks for a rename or leaves chapters outside their folder. */
internal class WorkFolderEvents(
    private val db: BusinessDatabase,
) {
    private val sequence = AtomicLong()

    fun revision(): Long = sequence.get()

    /** Advances the revision once the caller's transaction commits. */
    fun changed() = db.afterCommit(this) { sequence.incrementAndGet() }
}
