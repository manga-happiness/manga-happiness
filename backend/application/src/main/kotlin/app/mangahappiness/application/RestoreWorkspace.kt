package app.mangahappiness.application

import app.mangahappiness.application.models.RestoreAccount
import app.mangahappiness.application.models.RestoreFileHeader
import app.mangahappiness.application.models.RestoreImpact
import app.mangahappiness.application.models.RestoreOptions
import app.mangahappiness.application.models.RestorePlan
import app.mangahappiness.application.models.RestorePreparation
import app.mangahappiness.application.models.RestoreReport
import app.mangahappiness.application.models.RestoreSession
import app.mangahappiness.application.models.ScannedOutput
import app.mangahappiness.application.models.StagedImportItem
import java.io.InputStream

/**
 * The restore work folder: the uploaded backup, the prepared database copy, the session state and,
 * once applied, the completion marker the next start swaps the database from. It never touches the
 * live database except to read a consistent safety copy when a restore is applied.
 */
interface RestoreWorkspace {
    /** The current session, or null. */
    fun session(): RestoreSession?

    fun save(session: RestoreSession)

    /** Starts a session; [BackupFailure] `RESTORE_IN_PROGRESS` while another is open. */
    fun begin(
        id: String,
        keepDownloads: Boolean,
        createdAt: Long,
    ): RestoreSession

    /** Stores the uploaded backup (at most [maxBytes]) and returns its open header. */
    fun receive(
        input: InputStream,
        maxBytes: Long,
    ): RestoreFileHeader

    /**
     * Decrypts and verifies the uploaded file, refuses a newer schema (`BACKUP_NEWER_SCHEMA`) or a
     * history this server cannot migrate (`BACKUP_UNSUPPORTED_SCHEMA`), migrates an older copy in
     * isolation and analyses it against the live state and the account of [restorerId]. Nothing of
     * the server changes.
     */
    fun prepare(
        password: String?,
        restorerId: String?,
    ): RestorePreparation

    /**
     * Simulates replacing [groups] with [options] on a fresh copy of the live database and returns
     * what it removes outside them; nothing of the server changes.
     */
    fun impact(
        groups: Set<String>,
        options: RestoreOptions,
        account: RestoreAccount?,
    ): RestoreImpact

    /** The headers the backup's secrets hold for repository [url]; empty without them. */
    fun repositoryHeaders(url: String): List<RepositoryHeader>

    /** The platform outputs in the download folder with the identity their manifests declare. */
    fun outputs(): List<ScannedOutput>

    /** Copies output [jobId] into a private import session for the import pipeline; null when it is gone. */
    fun stage(jobId: String): Pair<String, StagedImportItem>?

    /** Removes what [stage] created. */
    fun unstage(sessionId: String)

    /**
     * Applies [plan]: takes the local safety copy of the live database, builds the restored database
     * from it (the groups of the file replaced by identity, works, progress, downloads, secrets under
     * the local key, sessions, uninstalled sources) and writes the completion marker. The swap happens
     * at the next start. A result without an enabled administrator is `RESTORE_NO_ADMIN`.
     */
    fun apply(plan: RestorePlan): RestoreReport

    /** Ends the session and deletes its files; the safety copy and the last report stay. */
    fun discard()

    /** True when a safety copy of the state before the last restore exists. */
    fun undoAvailable(): Boolean

    /** Writes the marker that swaps the safety copy back at the next start. */
    fun requestUndo()

    /** The report of the last applied restore or undo, or null. */
    fun report(): RestoreReport?
}
