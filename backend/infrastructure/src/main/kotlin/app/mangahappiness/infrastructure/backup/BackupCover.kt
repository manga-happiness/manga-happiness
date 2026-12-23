package app.mangahappiness.infrastructure.backup

/** A stored cover as its row describes it; its file travels in the backup as `covers/<library id>.<extension>`. */
internal data class BackupCover(
    val libraryId: String,
    val sha256: String,
    val contentType: String,
    val bytes: Long,
)
