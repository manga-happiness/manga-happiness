package app.mangahappiness.domain.models.backup

/**
 * A backup file in the server's backup folder: its opaque [id] (the file name), when and by whom it
 * was created, the groups it declares, its size and whether a password encrypts it.
 */
data class StoredBackup(
    val id: String,
    val createdAt: Long,
    val origin: BackupOrigin,
    val groups: Set<BackupGroup>,
    val bytes: Long,
    val encrypted: Boolean,
)
