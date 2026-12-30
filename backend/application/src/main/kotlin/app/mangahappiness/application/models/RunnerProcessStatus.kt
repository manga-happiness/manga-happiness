package app.mangahappiness.application.models

/**
 * Public state of the runner process: [state] (`STOPPED`, `STARTING`, `READY`, `DRAINING`,
 * `BACKOFF`), the running [generation] and [version] (null while stopped), whether that version is
 * a downloaded [release] rather than the bundled runner, its resident memory in bytes when known,
 * its active operations, the stable reason the last generation ended or failed, and whether it tries [severalSolvers]
 * and delivers their pages, and whether it passes [siteChecks] in their browsers, which an older release does not (null
 * while stopped).
 */
data class RunnerProcessStatus(
    val state: String,
    val generation: Long?,
    val version: String?,
    val release: Boolean,
    val residentBytes: Long?,
    val activeOperations: Int,
    val lastEnd: String?,
    val failure: String?,
    val severalSolvers: Boolean? = null,
    val siteChecks: Boolean? = null,
)
