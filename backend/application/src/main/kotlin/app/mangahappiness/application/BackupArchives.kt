package app.mangahappiness.application

import app.mangahappiness.application.models.BackupFileContent
import app.mangahappiness.domain.models.backup.BackupGroup
import app.mangahappiness.domain.models.backup.BackupOrigin
import app.mangahappiness.domain.models.backup.StoredBackup

/**
 * The backup files in the server's backup folder. Creating one takes a consistent snapshot of the
 * business database without stopping the application and writes a `.mhbackup` file atomically; a
 * failure leaves no partial file. Ids are opaque file names, validated before any file access.
 */
interface BackupArchives {
    /**
     * Creates a backup of [groups] (already validated) encrypted with [password] when given.
     * Throws [BackupFailure] `BACKUP_INSUFFICIENT_SPACE` before writing when the folder cannot hold it.
     */
    fun create(
        groups: Set<BackupGroup>,
        origin: BackupOrigin,
        password: String?,
    ): StoredBackup

    /** The bytes the stored covers take, which a backup with their group adds. */
    fun coversBytes(): Long

    /** Every readable backup, newest first. */
    fun list(): List<StoredBackup>

    fun find(id: String): StoredBackup?

    /** The bytes of backup [id] as stored, or null when it does not exist. */
    fun open(id: String): BackupFileContent?

    /** Deletes backup [id]; false when it did not exist. */
    fun delete(id: String): Boolean
}
