package app.mangahappiness.application.models

/** The stable [code] of the latest failed automatic backup and when it happened. */
data class BackupFailureRecord(
    val code: String,
    val at: Long,
)
