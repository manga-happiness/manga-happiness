package app.mangahappiness.domain.models.imports

/**
 * A durable chapter import of one curator or administrator. A draft survives the browser and the
 * server and expires at [expiresAt] (moved forward by every activity); a confirmed session waits in
 * the server queue at [queuePosition] (from [queuedAt]) and never expires, and a finished one stays
 * in the history from [finishedAt] until it is removed. [attempt] grows every time the queue takes
 * the session to apply it, so a late write of an earlier attempt is refused. [revision] grows with
 * every change.
 */
data class ChapterImportSession(
    val id: String,
    val ownerId: String,
    val state: ImportSessionState,
    val replaceExisting: Boolean = false,
    val uploadedFiles: Int = 0,
    val uploadedBytes: Long = 0,
    val revision: Long = 1,
    val createdAt: Long,
    val updatedAt: Long,
    val expiresAt: Long,
    val queuePosition: Int? = null,
    val queuedAt: Long? = null,
    val finishedAt: Long? = null,
    val attempt: Long = 0,
)
