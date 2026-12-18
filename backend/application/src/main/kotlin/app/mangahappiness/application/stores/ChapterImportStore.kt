package app.mangahappiness.application.stores

import app.mangahappiness.application.models.ImportItemCounts
import app.mangahappiness.application.models.ImportMoveOutcome
import app.mangahappiness.application.models.ImportPendingSpace
import app.mangahappiness.application.models.ImportQueuedChapter
import app.mangahappiness.application.models.ImportSessionPage
import app.mangahappiness.domain.models.imports.ChapterImportItem
import app.mangahappiness.domain.models.imports.ChapterImportSession

/** Durable chapter import sessions and their items; every write is one short transaction. */
interface ChapterImportStore {
    fun create(session: ChapterImportSession)

    fun session(id: String): ChapterImportSession?

    /** Every session that was not discarded. */
    fun sessions(): List<ChapterImportSession>

    /** The owner's drafts (uploading, analyzing or in review), newest first. */
    fun drafts(ownerId: String): List<ChapterImportSession>

    /** The sessions of the queue (waiting, being applied or paused) by queue position. */
    fun queue(): List<ChapterImportSession>

    /** One page (from 1) of the finished sessions, newest finished first. */
    fun history(
        page: Int,
        size: Int,
    ): ImportSessionPage

    /**
     * The bytes every open session takes, with the files finished ones keep for a retry, and the
     * part in the drafts of [ownerId].
     */
    fun pendingSpace(ownerId: String): ImportPendingSpace

    /**
     * Saves [session] when the stored one still has its [ChapterImportSession.revision], storing it
     * with the next revision. Returns false when the session changed or was discarded meanwhile.
     */
    fun update(session: ChapterImportSession): Boolean

    /**
     * Puts [session] (at its revision, reviewed or done) at the end of the queue, as `QUEUED` at
     * [now], in the same transaction that reads the last position. Returns false when it changed
     * meanwhile.
     */
    fun enqueue(
        session: ChapterImportSession,
        now: Long,
    ): Boolean

    /**
     * Moves the queued session [id] right after [after], or to the start of the queue when [after]
     * is null, and renumbers the queue: the session being applied keeps the first place and cannot
     * move, and nothing goes before it.
     */
    fun move(
        id: String,
        after: String?,
    ): ImportMoveOutcome

    /** Deletes a finished session with its items; false when it is unknown or not finished. */
    fun removeFinished(id: String): Boolean

    /** Deletes every finished session with its items and returns their IDs. */
    fun clearHistory(): List<String>

    /** The item counts of each of [sessionIds]. */
    fun counts(sessionIds: List<String>): Map<String, ImportItemCounts>

    /** Marked items without a result of the queued sessions other than [except] that import a chapter of [libraryIds]. */
    fun queuedChapters(
        libraryIds: Set<String>,
        except: String,
    ): List<ImportQueuedChapter>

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
