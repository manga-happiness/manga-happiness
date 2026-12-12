package app.mangahappiness.application

/** A backup or restore operation failed; [code] is a stable public error code, never file content. */
class BackupFailure(
    val code: String,
) : RuntimeException("Backup failure: $code") {
    companion object {
        const val NOT_FOUND = "BACKUP_NOT_FOUND"
        const val INVALID_FILE = "BACKUP_INVALID_FILE"
        const val UNSUPPORTED_FORMAT = "BACKUP_UNSUPPORTED_FORMAT"
        const val PASSWORD_REQUIRED = "BACKUP_PASSWORD_REQUIRED"
        const val WRONG_PASSWORD = "BACKUP_WRONG_PASSWORD"
        const val CORRUPTED = "BACKUP_CORRUPTED"
        const val NEWER_SCHEMA = "BACKUP_NEWER_SCHEMA"
        const val UNSUPPORTED_SCHEMA = "BACKUP_UNSUPPORTED_SCHEMA"
        const val ALREADY_RUNNING = "BACKUP_ALREADY_RUNNING"
        const val INSUFFICIENT_SPACE = "BACKUP_INSUFFICIENT_SPACE"
        const val FAILED = "BACKUP_FAILED"
        const val RESTORE_NOT_FOUND = "RESTORE_NOT_FOUND"
        const val RESTORE_IN_PROGRESS = "RESTORE_IN_PROGRESS"
        const val RESTORE_INVALID_STEP = "RESTORE_INVALID_STEP"
        const val RESTORE_SOURCES_RUNNING = "RESTORE_SOURCES_RUNNING"
        const val RESTORE_INVALID_SELECTION = "RESTORE_INVALID_SELECTION"
        const val UNDO_UNAVAILABLE = "RESTORE_UNDO_UNAVAILABLE"

        /** The restored state would have no enabled administrator. */
        const val RESTORE_NO_ADMIN = "RESTORE_NO_ADMIN"
    }
}
