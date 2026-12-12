package app.mangahappiness.application.stores

import app.mangahappiness.application.models.BackupFailureRecord
import app.mangahappiness.domain.models.backup.BackupSettings

/** The automatic backup configuration and the backup password, one durable row. */
interface BackupSettingsStore {
    fun settings(): BackupSettings

    /** Saves the schedule fields of [value]; the last run and the password are kept. */
    fun saveSettings(value: BackupSettings): BackupSettings

    fun passwordSet(): Boolean

    /** The backup password in clear text, decrypted only to create a backup; null when none is set. */
    fun password(): String?

    /** Sets the password, or erases it with null. */
    fun savePassword(password: String?)

    /** Records the start of a scheduled run, before it writes any file. */
    fun markRun(at: Long)

    /** Turns the schedule off with [reason]; it runs again only when an administrator turns it back on. */
    fun disable(reason: String)

    /** The outcome of the latest automatic backup: a failure [code], or null after a success. */
    fun recordOutcome(
        code: String?,
        at: Long,
    )

    /** The latest automatic backup failure, or null. */
    fun lastFailure(): BackupFailureRecord?
}
