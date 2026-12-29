package app.mangahappiness.application.services

import app.mangahappiness.application.SourceManagementFailure
import app.mangahappiness.application.WorkLog
import app.mangahappiness.application.models.AutomaticSourceUpdates
import app.mangahappiness.application.stores.QueueStore
import app.mangahappiness.application.stores.SourceInstallationStore
import app.mangahappiness.domain.models.source.repository.RepositoryStatus
import app.mangahappiness.domain.services.SourceLifecycleBusinessService
import java.util.UUID

/**
 * Starts the updates of installed sources the catalog already offers, through the same operation a
 * person starts. It never installs a source and never queries a repository. An open update blocks new
 * downloads of its source, so a source with unfinished downloads (a paused one could stay for days) is
 * left waiting instead of holding them back, and a repository whose latest query failed is left out.
 */
class AutomaticSourceUpdateService(
    private val repositories: SourceRepositoryService,
    private val installations: SourceInstallationStore,
    private val queue: QueueStore,
    private val lifecycle: SourceLifecycleService,
    private val log: WorkLog = WorkLog.NONE,
    private val nextOperationId: () -> String = { UUID.randomUUID().toString() },
) {
    fun start(): AutomaticSourceUpdates {
        val current = repositories.repositories().filter { it.status == RepositoryStatus.CURRENT }.mapTo(mutableSetOf()) { it.id }
        val installed = installations.installations().filter { it.repositoryId in current }
        if (installed.isEmpty()) return AutomaticSourceUpdates(0, false)
        val offers = repositories.offersOf(installed.map { it.sourceId }).groupBy { it.source.descriptor.id }
        val operations = installations.operations().groupBy { it.sourceId }
        val updates =
            installed.mapNotNull { source ->
                SourceLifecycleBusinessService
                    .automaticUpdate(source, offers[source.sourceId].orEmpty(), operations[source.sourceId].orEmpty())
                    ?.let { source to it }
            }
        if (updates.isEmpty()) return AutomaticSourceUpdates(0, false)
        val downloading = queue.unfinished().mapTo(mutableSetOf()) { it.sourceId }
        val (waiting, ready) = updates.partition { (source, _) -> source.sourceId in downloading }
        val started =
            ready.count { (source, offer) ->
                log.within(mapOf("source" to source.sourceId)) {
                    try {
                        lifecycle.update(source.sourceId, source.revision, offer.id, offer.catalogRevision, nextOperationId())
                        log.info(
                            "Automatic update started from ${source.source.descriptor.version} to ${offer.source.descriptor.version}",
                        )
                        true
                    } catch (failure: SourceManagementFailure) {
                        // The source or the catalog changed meanwhile; the next run looks at it again.
                        log.warn("Automatic update not started: ${failure.code}")
                        false
                    }
                }
            }
        return AutomaticSourceUpdates(started, waiting.isNotEmpty())
    }
}
