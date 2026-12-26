package app.mangahappiness.application.services

import app.mangahappiness.application.WorkLog
import app.mangahappiness.application.models.PendingUpdateError
import app.mangahappiness.application.models.UpdateErrorFilter
import app.mangahappiness.application.models.UpdateErrorGroup
import app.mangahappiness.application.models.UpdateErrorPage
import app.mangahappiness.application.models.UpdateErrorWork
import app.mangahappiness.application.stores.LibraryUpdateErrorStore
import app.mangahappiness.application.stores.QueueStore
import app.mangahappiness.application.stores.SourceInstallationStore
import app.mangahappiness.domain.models.library.ChapterCheckRun
import app.mangahappiness.domain.models.source.session.Intervention
import java.util.Base64

/**
 * The library works whose latest chapter check failed and that were not updated since: their list,
 * a new attempt for them and the cleanup of the list. [reconcile] turns the works that waited for a
 * verification nobody solved into failures.
 */
class LibraryUpdateErrorService(
    private val store: LibraryUpdateErrorStore,
    private val checks: ChapterCheckCoordinator,
    private val sources: SourceService,
    private val queue: QueueStore,
    private val installations: SourceInstallationStore,
    private val management: ManagementService,
    private val covers: LibraryCoverService,
    private val now: () -> Long = System::currentTimeMillis,
    private val log: WorkLog = WorkLog.NONE,
) {
    fun count(): Int = store.count()

    /** Up to [limit] works that pass [filter], after the page [cursor] names. */
    fun page(
        filter: UpdateErrorFilter,
        cursor: String?,
        limit: Int,
    ): UpdateErrorPage {
        require(limit in 1..MAX_PAGE)
        val after = cursor?.let(::position)
        val pending = store.pending()
        val matching = matchingStatus(pending, filter)
        val listed = matching.filterNot { filter.hideNsfw && it.work.nsfw }.map { it to positionOf(it) }.sortedBy { it.second }
        val rest = if (after == null) listed else listed.filter { it.second > after }
        val page = rest.take(limit)
        val stored = covers.stored(page.map { it.first.work.libraryId })
        return UpdateErrorPage(
            listed.groupingBy { it.first.code to it.first.httpStatus }.eachCount().map { (reason, count) ->
                UpdateErrorGroup(reason.first, reason.second, count)
            },
            listed.size,
            matching.size - listed.size,
            pending.maxOfOrNull { it.failedAt } ?: 0,
            page.map { (error, _) ->
                val work = error.work
                UpdateErrorWork(error, management.libraryCoverUrl(work.libraryId, work.hasSourceCover, stored[work.libraryId]))
            },
            if (rest.size > page.size) token(page.last().second) else null,
        )
    }

    /** Checks again the pending works that pass [filter], or only [libraryId], in one manual run. */
    fun retry(
        filter: UpdateErrorFilter,
        libraryId: String? = null,
    ): ChapterCheckRun {
        val pending = store.pending()
        val chosen = if (libraryId == null) listed(pending, filter) else pending.filter { it.work.libraryId == libraryId }
        return checks.startRetry(chosen.filter { it.retryable }.sortedBy(::positionOf).map { it.work.libraryId })
    }

    /** Deletes the errors that pass [filter] and failed up to [asOf], so a failure the list did not show stays. */
    fun clear(
        filter: UpdateErrorFilter,
        asOf: Long,
    ): Int = store.clear(listed(store.pending(), filter).map { it.work.libraryId }, asOf)

    /**
     * Settles the works whose verification ended. A verification neither running nor recorded, or one
     * of a source revision replaced while it waited, ended with its runner. Never starts the runner.
     */
    fun reconcile() {
        val waiting = store.waitingInterventions()
        if (waiting.isEmpty()) return
        val live = sources.liveInterventions()?.associateBy { it.id } ?: return
        val recorded = queue.interventions().associateBy { it.id }
        for (id in waiting) {
            val intervention = live[id] ?: recorded[id]?.takeIf { it.state in Intervention.TERMINAL_STATES || current(it) }
            val reason = if (intervention == null) RUNNER_STOPPED else endReason(intervention) ?: continue
            val failed = store.endWaiting(id, if (reason in RESOLVED) null else "$VERIFICATION$reason", now())
            log.within(intervention?.let { mapOf("source" to it.sourceId) }.orEmpty()) {
                failed.forEach { log.warn("Chapter check work failed after waiting library=$it code=$VERIFICATION$reason") }
            }
        }
    }

    /** Why [intervention] ended, or null while it is open. */
    private fun endReason(intervention: Intervention): String? =
        if (intervention.state in Intervention.TERMINAL_STATES) intervention.endReason ?: intervention.state else null

    /** Whether the queue still records how [intervention] ends: it drops the ones of a replaced source revision. */
    private fun current(intervention: Intervention): Boolean =
        intervention.sourceRevision == null ||
            installations.installation(intervention.sourceId)?.revision == intervention.sourceRevision

    private fun listed(
        pending: List<PendingUpdateError>,
        filter: UpdateErrorFilter,
    ): List<PendingUpdateError> = matchingStatus(pending, filter).filterNot { filter.hideNsfw && it.work.nsfw }

    private fun matchingStatus(
        pending: List<PendingUpdateError>,
        filter: UpdateErrorFilter,
    ): List<PendingUpdateError> {
        val matching = management.matchingLibraryIds(pending.map { it.work.libraryId }, filter.status)
        return pending.filter { it.work.libraryId in matching }
    }

    /** Where a work sits in the list: by reason, then by title. */
    private data class Position(
        val code: String,
        val httpStatus: Int,
        val title: String,
        val libraryId: String,
    ) : Comparable<Position> {
        override fun compareTo(other: Position): Int =
            compareValuesBy(this, other, Position::code, Position::httpStatus, Position::title, Position::libraryId)
    }

    private fun positionOf(error: PendingUpdateError) =
        Position(error.code, error.httpStatus ?: 0, foldedLibraryTitle(error.work.title), error.work.libraryId)

    private fun token(position: Position): String =
        Base64.getUrlEncoder().withoutPadding().encodeToString(
            listOf(
                position.code,
                position.httpStatus.toString(),
                position.libraryId,
                position.title,
            ).joinToString("\n").encodeToByteArray(),
        )

    private fun position(token: String): Position {
        val parts =
            Base64
                .getUrlDecoder()
                .decode(token)
                .decodeToString()
                .split("\n", limit = 4)
        require(parts.size == 4)
        return Position(parts[0], requireNotNull(parts[1].toIntOrNull()), parts[3], parts[2])
    }

    private companion object {
        const val MAX_PAGE = 100
        const val VERIFICATION = "VERIFICATION_"

        /** The site lets the server in, or a solver delivers its pages: the works can be checked again. */
        val RESOLVED = setOf("RESOLVED", "PAGES_DELIVERED")
        const val RUNNER_STOPPED = "RUNNER_STOPPED"
    }
}
