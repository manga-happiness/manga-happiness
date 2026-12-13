package app.mangahappiness.application.models

/** A work identity as recorded by the backup, before conversion by its source. */
data class MihonWorkIdentity(
    val source: Long,
    val url: String,
)
