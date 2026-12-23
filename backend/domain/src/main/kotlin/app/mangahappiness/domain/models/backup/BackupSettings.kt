package app.mangahappiness.domain.models.backup

/**
 * The automatic backup configuration: its own group selection, the interval in hours, whether it
 * encrypts with its password, whether it runs and why it was turned off, and how many automatic
 * backups are kept: past [retention], each new one replaces the oldest. [lastRunAt] is when the last
 * scheduled run started.
 */
data class BackupSettings(
    val groups: Set<BackupGroup> = DEFAULT_GROUPS,
    val intervalHours: Int = 24,
    val usePassword: Boolean = false,
    val enabled: Boolean = false,
    val disabledReason: String? = null,
    val retention: Int = DEFAULT_RETENTION,
    val lastRunAt: Long? = null,
) {
    companion object {
        /** The automatic backup turned itself off because it needs a password that does not exist. */
        const val PASSWORD_MISSING = "PASSWORD_MISSING"
        const val MIN_INTERVAL_HOURS = 1
        const val MAX_INTERVAL_HOURS = 720
        const val MIN_RETENTION = 1
        const val MAX_RETENTION = 365
        const val DEFAULT_RETENTION = 5

        /** Every group except the readable secrets and the covers, whose files can be large. */
        val DEFAULT_GROUPS: Set<BackupGroup> = BackupGroup.COMPLETE - BackupGroup.SECRETS
    }
}
