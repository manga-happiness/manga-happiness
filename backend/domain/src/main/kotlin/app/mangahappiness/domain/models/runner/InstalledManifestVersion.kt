package app.mangahappiness.domain.models.runner

/** The source manifest version of an installed source, which an eligible runner release must support. */
data class InstalledManifestVersion(
    val sourceId: String,
    val sourceName: String,
    val manifestVersion: Long,
)
