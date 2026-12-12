package app.mangahappiness.domain.models.imports

/**
 * A durable chapter import of one curator or administrator. It survives the browser and the
 * server, expires at [expiresAt] (moved forward by every activity) and keeps its report until
 * discarded or expired. [revision] grows with every change.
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
)
