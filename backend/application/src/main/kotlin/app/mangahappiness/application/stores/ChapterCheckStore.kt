package app.mangahappiness.application.stores

import app.mangahappiness.domain.models.library.ChapterCheckItem
import app.mangahappiness.domain.models.library.ChapterCheckRun
import app.mangahappiness.domain.models.library.ChapterCheckSettings
import app.mangahappiness.domain.models.library.CheckRunState
import app.mangahappiness.domain.models.library.DiscoveryOrigin
import app.mangahappiness.domain.models.library.WorkCheckSchedule

/** The chapter check schedule, its runs and the check schedule of each library work. */
interface ChapterCheckStore {
    fun settings(): ChapterCheckSettings

    fun saveSettings(value: ChapterCheckSettings): ChapterCheckSettings

    /** When the last scheduled run started, or null. */
    fun lastScheduledAt(): Long?

    /**
     * Records a new run unless one is running, in one transaction: null when another run is
     * running. A scheduled run also records its start as the last scheduled one.
     */
    fun start(
        id: String,
        origin: DiscoveryOrigin,
        libraryId: String?,
        at: Long,
    ): ChapterCheckRun?

    fun record(
        runId: String,
        item: ChapterCheckItem,
    )

    fun finish(
        runId: String,
        state: CheckRunState,
        at: Long,
    )

    /** Marks every running run as interrupted, as after a restart; returns how many. */
    fun interruptRunning(at: Long): Int

    fun running(): ChapterCheckRun?

    /** The latest finished run, with its items. */
    fun latestFinished(): ChapterCheckRun?

    fun schedules(): Map<String, WorkCheckSchedule>

    fun schedule(libraryId: String): WorkCheckSchedule

    fun saveSchedule(value: WorkCheckSchedule): WorkCheckSchedule
}
