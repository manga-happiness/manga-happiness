package app.mangahappiness.domain.models.download

/**
 * An output to delete outside any transaction, recorded with the change that left it without a
 * downloaded chapter. It is deleted only when its manifest names [downloadId], and never while a
 * downloaded chapter with that id exists.
 */
data class OutputRemoval(
    val id: Int,
    val relativePath: String,
    val downloadId: String,
    val reason: String,
    val createdAt: Long,
)
