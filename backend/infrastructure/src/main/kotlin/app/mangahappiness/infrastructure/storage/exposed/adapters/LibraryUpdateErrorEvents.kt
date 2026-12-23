package app.mangahappiness.infrastructure.storage.exposed.adapters

import app.mangahappiness.infrastructure.storage.exposed.BusinessDatabase
import java.util.concurrent.atomic.AtomicLong

/** Revision of the pending update errors, advanced after a commit that changes them or starts or ends a run. */
class LibraryUpdateErrorEvents internal constructor(
    private val db: BusinessDatabase,
) {
    private val sequence = AtomicLong()

    fun revision(): Long = sequence.get()

    /** Advances the revision once the caller's transaction commits. */
    internal fun changed() = db.afterCommit(this) { sequence.incrementAndGet() }
}
