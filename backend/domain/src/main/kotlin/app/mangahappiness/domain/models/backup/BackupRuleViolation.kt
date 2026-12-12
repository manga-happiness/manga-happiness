package app.mangahappiness.domain.models.backup

/** A backup or restore request was rejected before changing anything; [code] is a stable public error code. */
class BackupRuleViolation(
    val code: String,
) : RuntimeException("Backup rule: $code") {
    companion object {
        const val INVALID_GROUPS = "BACKUP_INVALID_GROUPS"
        const val INVALID_INTERVAL = "BACKUP_INVALID_INTERVAL"
        const val INVALID_RETENTION = "BACKUP_INVALID_RETENTION"
        const val INVALID_PASSWORD = "BACKUP_INVALID_PASSWORD"
        const val PASSWORD_REQUIRED = "BACKUP_PASSWORD_REQUIRED"
    }
}
