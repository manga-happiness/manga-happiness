package app.mangahappiness.application.models

/** What the open header of an uploaded backup declares, readable without its password. */
data class RestoreFileHeader(
    val createdAt: Long,
    val origin: String,
    val groups: List<String>,
    val encrypted: Boolean,
    val applicationVersion: String,
    val schemaVersion: String,
)
