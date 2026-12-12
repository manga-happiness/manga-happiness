package app.mangahappiness.application.models

/**
 * A source referenced by the backup: its repository, the version and hash it had, the version the
 * repository offers now and the reinstallation state with its stable failure [reason].
 */
data class RestoreSource(
    val sourceId: String,
    val repositoryUrl: String?,
    val backupVersion: String,
    val backupHash: String,
    val offeredVersion: String? = null,
    val state: RestoreSourceState = RestoreSourceState.PENDING,
    val reason: String? = null,
    val operationId: String? = null,
    val installedVersion: String? = null,
) {
    companion object {
        const val REPOSITORY_UNAVAILABLE = "REPOSITORY_UNAVAILABLE"
        const val HEADERS_MISSING = "HEADERS_MISSING"
        const val NOT_OFFERED = "NOT_OFFERED"
        const val LOCAL_FILE = "LOCAL_FILE"
        const val INTEGRITY = "INTEGRITY"
        const val INCOMPATIBLE = "INCOMPATIBLE"
        const val INSTALL_FAILED = "INSTALL_FAILED"
        const val NOT_CONFIRMED = "NOT_CONFIRMED"
    }
}
