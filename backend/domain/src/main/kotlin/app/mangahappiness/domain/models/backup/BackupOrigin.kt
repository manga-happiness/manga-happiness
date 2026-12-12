package app.mangahappiness.domain.models.backup

/** Who created a backup: an administrator now, or the schedule. Only automatic backups count for retention. */
enum class BackupOrigin {
    MANUAL,
    AUTOMATIC,
}
