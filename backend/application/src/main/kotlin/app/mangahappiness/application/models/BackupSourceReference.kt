package app.mangahappiness.application.models

/**
 * An installed source as a backup keeps it: only its identity, origin, version and package hash,
 * never the package. [repositoryUrl] is null for a source installed from a local file.
 */
data class BackupSourceReference(
    val sourceId: String,
    val repositoryId: String?,
    val repositoryUrl: String?,
    val originKind: String,
    val version: String,
    val hash: String,
)
