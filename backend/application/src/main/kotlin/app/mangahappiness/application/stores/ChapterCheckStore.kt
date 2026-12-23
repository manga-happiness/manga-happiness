package app.mangahappiness.application.stores

import app.mangahappiness.application.models.CheckAttempt
import app.mangahappiness.domain.models.library.ChapterCheckItem
import app.mangahappiness.domain.models.library.ChapterCheckItemPage
import app.mangahappiness.domain.models.library.ChapterCheckRun
import app.mangahappiness.domain.models.library.ChapterCheckSettings
import app.mangahappiness.domain.models.library.CheckRunScope
import app.mangahappiness.domain.models.library.CheckRunState
import app.mangahappiness.domain.models.library.DiscoveryOrigin
import app.mangahappiness.domain.models.library.WorkCheckSchedule
import app.mangahappiness.domain.models.library.WorkReadingSummary

/** The automatic updates, their runs and the automatic update of each library work. */
interface ChapterCheckStore {
    fun settings(): ChapterCheckSettings

    /**
     * Saves [value]; with [anchor], the cron time treated as already attended becomes it, so a new
     * expression or the updates turned back on never fire for a time that passed before.
     */
    fun saveSettings(
        value: ChapterCheckSettings,
        anchor: Long? = null,
    ): ChapterCheckSettings

    /** The instant of the last cron time already attended, or null before the first one. */
    fun lastFireSlot(): Long?

    /** Whether a cron time came while another run was running and still waits for its run. */
    fun firePending(): Boolean

    /** Records [slot] as attended and whether its run still waits for another run to end. */
    fun markFired(
        slot: Long?,
        pending: Boolean,
    )

    /**
     * Records a new run and its [planned] works as pending, unless one is running, in one
     * transaction: null when another run is running.
     */
    fun start(
        id: String,
        origin: DiscoveryOrigin,
        libraryId: String?,
        at: Long,
        planned: List<ChapterCheckItem> = emptyList(),
        scope: CheckRunScope = if (libraryId == null) CheckRunScope.LIBRARY else CheckRunScope.WORK,
    ): ChapterCheckRun?

    /**
     * Records how a work of [runId] ended, over its pending item when it was planned. The [attempt]
     * of a work whose own query failed or was blocked becomes, in the same transaction, the pending
     * update error of the work or the verification it waits for.
     */
    fun record(
        runId: String,
        item: ChapterCheckItem,
        attempt: CheckAttempt? = null,
    )

    fun finish(
        runId: String,
        state: CheckRunState,
        at: Long,
    )

    /**
     * After a restart: marks every running manual run as interrupted, its pending works left
     * unchecked, and answers the running automatic run to resume, if any.
     */
    fun recoverRunning(at: Long): ChapterCheckRun?

    /** The works of [runId] planned and not checked yet, in check order. */
    fun pendingWorks(runId: String): List<String>

    fun running(): ChapterCheckRun?

    /** The latest finished run. */
    fun latestFinished(): ChapterCheckRun?

    /** Up to [limit] works of [runId] in check order, after the page [cursor] names; null for an unknown run. */
    fun items(
        runId: String,
        cursor: String?,
        limit: Int,
    ): ChapterCheckItemPage?

    fun schedules(): Map<String, WorkCheckSchedule>

    fun schedule(libraryId: String): WorkCheckSchedule

    fun saveSchedule(value: WorkCheckSchedule): WorkCheckSchedule

    /** How the enabled accounts with each of [libraryIds] in their personal library read it. */
    fun readingSummaries(libraryIds: Collection<String>): Map<String, WorkReadingSummary>
}
