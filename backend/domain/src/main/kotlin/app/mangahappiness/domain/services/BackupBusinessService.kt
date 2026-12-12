package app.mangahappiness.domain.services

import app.mangahappiness.domain.models.backup.BackupGroup
import app.mangahappiness.domain.models.backup.BackupOrigin
import app.mangahappiness.domain.models.backup.BackupRuleViolation
import app.mangahappiness.domain.models.backup.BackupSettings
import app.mangahappiness.domain.models.backup.StoredBackup

/** The rules of backup selections, schedules and retention. */
object BackupBusinessService {
    private const val HOUR = 3_600_000L

    /**
     * The selection, rejected with [BackupRuleViolation.INVALID_GROUPS] when it is empty or a group
     * misses one of its prerequisites (such as Bibliotecas pessoais without the server library, or
     * Leitura without "Usuários").
     */
    fun selection(groups: Collection<BackupGroup>): Set<BackupGroup> {
        val selected = groups.toSet()
        if (selected.isEmpty() || selected.any { group -> !selected.containsAll(group.prerequisites()) }) {
            throw BackupRuleViolation(BackupRuleViolation.INVALID_GROUPS)
        }
        return selected
    }

    /** The groups of [ids], rejecting unknown ids. */
    fun groups(ids: Collection<String>): Set<BackupGroup> =
        ids.mapTo(mutableSetOf()) { BackupGroup.fromId(it) ?: throw BackupRuleViolation(BackupRuleViolation.INVALID_GROUPS) }

    /** [selection] without [removed] and every group that depends on it, directly or not. */
    fun withoutGroup(
        selection: Set<BackupGroup>,
        removed: BackupGroup,
    ): Set<BackupGroup> {
        var remaining = selection - removed
        while (true) {
            val next = remaining.filterTo(mutableSetOf()) { remaining.containsAll(it.prerequisites()) }
            if (next == remaining) return remaining
            remaining = next
        }
    }

    /** A validated schedule configuration. */
    fun settings(value: BackupSettings): BackupSettings {
        if (value.intervalHours !in BackupSettings.MIN_INTERVAL_HOURS..BackupSettings.MAX_INTERVAL_HOURS) {
            throw BackupRuleViolation(BackupRuleViolation.INVALID_INTERVAL)
        }
        val retentions = BackupSettings.MIN_RETENTION..BackupSettings.MAX_RETENTION
        if (value.retention !in retentions) {
            throw BackupRuleViolation(BackupRuleViolation.INVALID_RETENTION)
        }
        return value.copy(groups = selection(value.groups))
    }

    /**
     * When the next scheduled backup is due, or null while the schedule is off. A first run is due at
     * once; runs missed while the server was off collapse into one due now, after which the next one
     * follows the interval from that run.
     */
    fun nextRunAt(
        settings: BackupSettings,
        now: Long,
    ): Long? {
        if (!settings.enabled) return null
        val last = settings.lastRunAt ?: return now
        return last + settings.intervalHours * HOUR
    }

    /** The automatic backups beyond the newest [retention]; manual backups are never expired. */
    fun expired(
        backups: List<StoredBackup>,
        retention: Int,
    ): List<StoredBackup> =
        backups
            .filter { it.origin == BackupOrigin.AUTOMATIC }
            .sortedWith(compareByDescending<StoredBackup> { it.createdAt }.thenByDescending { it.id })
            .drop(retention)
}
