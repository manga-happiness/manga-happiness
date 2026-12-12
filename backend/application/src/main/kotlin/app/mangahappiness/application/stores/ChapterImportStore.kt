package app.mangahappiness.application.stores

import app.mangahappiness.domain.models.imports.ChapterImportItem
import app.mangahappiness.domain.models.imports.ChapterImportSession

/** Durable chapter import sessions and their items; every write is one short transaction. */
interface ChapterImportStore {
    fun create(session: ChapterImportSession)

    fun session(id: String): ChapterImportSession?

    /** The owner's newest session that was not discarded. */
    fun latest(ownerId: String): ChapterImportSession?

    /** Every session that was not discarded. */
    fun sessions(): List<ChapterImportSession>

    /**
     * Saves [session] when the stored one still has its [ChapterImportSession.revision], storing it
     * with the next revision. Returns false when the session changed or was discarded meanwhile.
     */
    fun update(session: ChapterImportSession): Boolean

    /** The items of a session in their position order. */
    fun items(sessionId: String): List<ChapterImportItem>

    /** Replaces every item of a session, as an analysis does. */
    fun replaceItems(
        sessionId: String,
        items: List<ChapterImportItem>,
    )

    /** Saves changed items of one session; unknown items are ignored. */
    fun updateItems(items: List<ChapterImportItem>)

    /** Marks the session discarded and deletes its items; false when it was already discarded or is unknown. */
    fun discard(
        sessionId: String,
        now: Long,
    ): Boolean
}
