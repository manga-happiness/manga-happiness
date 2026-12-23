package app.mangahappiness.infrastructure.backup

import app.mangahappiness.application.models.BackupSourceReference

/**
 * What a snapshot produced next to its filtered database file: the Flyway [schemaVersion] of the
 * copy, the installed [sources] as references, with the secrets group the decrypted [secrets] and
 * with the covers group the [covers] its rows describe.
 */
internal class BackupSnapshot(
    val schemaVersion: String,
    val sources: List<BackupSourceReference>,
    val secrets: List<BackupSecret>,
    val covers: List<BackupCover> = emptyList(),
)
