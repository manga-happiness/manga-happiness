package app.mangahappiness.application.stores

import app.mangahappiness.application.models.ChapterMaintenanceStartResult
import app.mangahappiness.domain.models.maintenance.ChapterMaintenanceItem
import app.mangahappiness.domain.models.maintenance.ChapterMaintenanceKind
import app.mangahappiness.domain.models.maintenance.ChapterMaintenanceOutcome
import app.mangahappiness.domain.models.maintenance.ChapterMaintenanceRun
import app.mangahappiness.domain.models.maintenance.ChapterMaintenanceState
import app.mangahappiness.domain.models.maintenance.ChapterMaintenanceTask

/**
 * The durable chapter maintenance runs of every kind: at most one active run (running or
 * cancelling) across all kinds, the latest finished run of each kind, and the chapters fixed in each.
 * Every write is one short transaction that also raises the run's revision; nothing here touches
 * files.
 *
 * Invariants:
 * - [start] records the run and all its items in the same transaction, after checking that no run of
 *   any kind is active (a partial unique index across kinds is the backstop) and that every chosen
 *   category exists.
 * - An item leaves `PENDING` only once, through [finishItem], and only while its run is active; the
 *   run's counters change in that same transaction, so they always add up to its total.
 * - A final state ([ChapterMaintenanceState.CANCELLED], `COMPLETED`, `FAILED`) never changes again.
 * - Revisions only grow, across runs and kinds: a new run starts above every revision before it.
 */
interface ChapterMaintenanceStore {
    /**
     * Records a run [id] doing [task], started by [requestedBy] at [at], fixing as its items, in
     * processing order, every downloaded chapter when [categoryIds] is empty, else the downloaded
     * chapters of server library works in at least one of [categoryIds] (the same scope for every
     * kind). Deletes the finished runs of the same kind before it, so only the latest of each kind is
     * kept.
     */
    fun start(
        id: String,
        task: ChapterMaintenanceTask,
        categoryIds: Set<String>,
        requestedBy: String?,
        at: Long,
    ): ChapterMaintenanceStartResult

    /** The active run of [kind], or else the latest finished run of [kind]; null before its first run. */
    fun current(kind: ChapterMaintenanceKind): ChapterMaintenanceRun?

    /** The active run of any kind, if any. */
    fun active(): ChapterMaintenanceRun?

    /** The greatest revision of every run of every kind, 0 before the first run; cheap enough to poll. */
    fun revision(): Long

    /** The pending item of [runId] with the lowest position, while the run is active. */
    fun nextPending(runId: String): ChapterMaintenanceItem?

    /** Every item of [runId], in position order. */
    fun items(runId: String): List<ChapterMaintenanceItem>

    /**
     * Ends the pending item [downloadId] of the active run [runId] with [outcome] (never `PENDING`)
     * and [code] (only for `FAILED`), counting it. Returns the updated run, or null when the item was
     * not pending or the run is not active, in which case nothing changed.
     */
    fun finishItem(
        runId: String,
        downloadId: String,
        outcome: ChapterMaintenanceOutcome,
        code: String?,
    ): ChapterMaintenanceRun?

    /**
     * Moves the running run, of any kind, to cancelling; returns the active run (unchanged when it was
     * already cancelling), or null when no run is active.
     */
    fun requestCancel(): ChapterMaintenanceRun?

    /**
     * Ends the active run [runId] in the final [state] at [at], with its counts at that moment.
     * Returns the finished run, or null when [runId] was not active (nothing changed).
     */
    fun finish(
        runId: String,
        state: ChapterMaintenanceState,
        at: Long,
    ): ChapterMaintenanceRun?
}
