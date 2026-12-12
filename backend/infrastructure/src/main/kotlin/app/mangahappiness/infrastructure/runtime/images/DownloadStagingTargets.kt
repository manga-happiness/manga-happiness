package app.mangahappiness.infrastructure.runtime.images

/**
 * Where download images stream: the staging file of the page an operation downloads, or null when
 * no download announced that operation (its bytes then go to a private temporary file).
 */
fun interface DownloadStagingTargets {
    fun open(operationId: String): DownloadStagingTarget?
}
