package app.mangahappiness.application.services

import app.mangahappiness.application.BackupArchives
import app.mangahappiness.application.BackupChanges
import app.mangahappiness.application.BackupFailure
import app.mangahappiness.application.models.BackupFailureRecord
import app.mangahappiness.application.models.BackupFileContent
import app.mangahappiness.application.stores.BackupSettingsStore
import app.mangahappiness.domain.models.backup.BackupGroup
import app.mangahappiness.domain.models.backup.BackupOrigin
import app.mangahappiness.domain.models.backup.BackupRuleViolation
import app.mangahappiness.domain.models.backup.BackupSettings
import app.mangahappiness.domain.models.backup.StoredBackup
import app.mangahappiness.domain.services.BackupBusinessService

/**
 * Backups for administrators: manual ones with the selection and optional password chosen on
 * screen, and the automatic schedule with its own selection and password, keeping the newest
 * automatic backups in rotation (past the retention, each new one replaces the oldest). A schedule that needs the password and finds none turns itself
 * off with [BackupSettings.PASSWORD_MISSING] instead of creating an unencrypted file. The schedule
 * pauses while a restore applies.
 */
class BackupService(
    private val archives: BackupArchives,
    private val settings: BackupSettingsStore,
    private val changes: BackupChanges,
    private val now: () -> Long = System::currentTimeMillis,
) {
    @Volatile private var paused = false

    fun backups(): List<StoredBackup> = archives.list()

    /** The bytes the stored covers take, which a backup with their group adds. */
    fun coversBytes(): Long = archives.coversBytes()

    fun settings(): BackupSettings = settings.settings()

    fun passwordSet(): Boolean = settings.passwordSet()

    fun lastFailure(): BackupFailureRecord? = settings.lastFailure()

    fun nextRunAt(): Long? = BackupBusinessService.nextRunAt(settings.settings(), now())

    /**
     * Creates a manual backup of [groups] now, encrypted with [password] when given; the password is
     * used for this file only and never stored. Manual backups never count for the retention.
     */
    fun create(
        groups: Set<BackupGroup>,
        password: String? = null,
    ): StoredBackup {
        val selection = BackupBusinessService.selection(groups)
        if (password != null) validPassword(password)
        return archives.create(selection, BackupOrigin.MANUAL, password).also { changes.changed() }
    }

    fun open(id: String): BackupFileContent = archives.open(id) ?: throw BackupFailure(BackupFailure.NOT_FOUND)

    fun delete(id: String) {
        if (!archives.delete(id)) throw BackupFailure(BackupFailure.NOT_FOUND)
        changes.changed()
    }

    /**
     * Saves the schedule. Turning it on with "use password" while no password exists is rejected;
     * saving clears a previous automatic deactivation.
     */
    fun saveSettings(
        value: BackupSettings,
        afterCommit: (() -> Unit) -> Unit = { it() },
    ): BackupSettings {
        val valid = BackupBusinessService.settings(value)
        if (valid.enabled && valid.usePassword && !settings.passwordSet()) throw BackupRuleViolation(BackupRuleViolation.PASSWORD_REQUIRED)
        val current = settings.settings()
        return settings
            .saveSettings(valid.copy(disabledReason = if (valid.enabled) null else current.disabledReason, lastRunAt = current.lastRunAt))
            .also { afterCommit(changes::changed) }
    }

    /**
     * Sets the password of the automatic backups, or removes it with null; it is never trimmed or
     * returned. Manual backups never use it: each one takes its own password when created.
     */
    fun savePassword(
        password: String?,
        afterCommit: (() -> Unit) -> Unit = { it() },
    ) {
        if (password != null) validPassword(password)
        settings.savePassword(password)
        afterCommit(changes::changed)
    }

    private fun validPassword(password: String) {
        if (password.isEmpty() || password.length > MAX_PASSWORD) throw BackupRuleViolation(BackupRuleViolation.INVALID_PASSWORD)
    }

    /** Stops scheduled backups while a restore applies; they never resume in this process. */
    fun pause() {
        paused = true
    }

    /**
     * Runs the scheduled backup when it is due: at most one for every missed schedule, recorded
     * before it starts. Afterwards the automatic backups beyond the retention are deleted, oldest first.
     */
    @Synchronized
    fun tick() {
        if (paused) return
        val current = settings.settings()
        val due = BackupBusinessService.nextRunAt(current, now()) ?: return
        if (now() < due) return
        val password = if (current.usePassword) settings.password() else null
        if (current.usePassword && password == null) {
            settings.disable(BackupSettings.PASSWORD_MISSING)
            changes.changed()
            return
        }
        settings.markRun(now())
        try {
            archives.create(BackupBusinessService.selection(current.groups), BackupOrigin.AUTOMATIC, password)
        } catch (failure: BackupFailure) {
            settings.recordOutcome(failure.code, now())
            changes.changed()
            return
        } catch (_: RuntimeException) {
            settings.recordOutcome(BackupFailure.FAILED, now())
            changes.changed()
            return
        }
        settings.recordOutcome(null, now())
        BackupBusinessService.expired(archives.list(), current.retention).forEach { archives.delete(it.id) }
        changes.changed()
    }

    private companion object {
        const val MAX_PASSWORD = 1024
    }
}
