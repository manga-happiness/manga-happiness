package app.mangahappiness.application.services

import app.mangahappiness.application.AutomationFailure
import app.mangahappiness.application.RunnerLeases
import app.mangahappiness.application.SourceFailure
import app.mangahappiness.application.WorkLog
import app.mangahappiness.application.models.RunnerLeaseKind
import app.mangahappiness.application.models.SourceWorkState
import app.mangahappiness.application.stores.CategoryStore
import app.mangahappiness.application.stores.ChapterCheckStore
import app.mangahappiness.domain.models.library.CategoryUse
import app.mangahappiness.domain.models.library.ChapterCheckItem
import app.mangahappiness.domain.models.library.ChapterCheckRun
import app.mangahappiness.domain.models.library.ChapterCheckSettings
import app.mangahappiness.domain.models.library.ChapterDiscovery
import app.mangahappiness.domain.models.library.CheckIntervalMode
import app.mangahappiness.domain.models.library.CheckOutcome
import app.mangahappiness.domain.models.library.CheckRunState
import app.mangahappiness.domain.models.library.DiscoveryOrigin
import app.mangahappiness.domain.models.library.LibraryEntry
import app.mangahappiness.domain.models.library.WorkCheckSchedule
import app.mangahappiness.domain.services.ChapterIntervalBusinessService
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.UUID
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Scheduled and manual chapter checks of library works. A run is persisted before it starts and
 * never overlaps another. Works of one source are checked in sequence and up to [parallelSources]
 * sources at once; a source that needs a human intervention is skipped for the rest of the run.
 * When the works of a source are done, [sourceFinished] receives the discoveries they produced.
 */
class ChapterCheckCoordinator(
    private val store: ChapterCheckStore,
    private val sources: SourceService,
    private val categories: CategoryStore,
    private val now: () -> Long = System::currentTimeMillis,
    private val zone: ZoneId = ZoneId.systemDefault(),
    private val parallelSources: Int = 3,
    private val sourceFinished: (List<ChapterDiscovery>) -> Unit = {},
    private val newId: () -> String = { UUID.randomUUID().toString() },
    private val leases: RunnerLeases = RunnerLeases.NONE,
    private val log: WorkLog = WorkLog.NONE,
) : AutoCloseable {
    private val runner: ExecutorService = Executors.newSingleThreadExecutor { Thread(it, "manga-chapter-checks").apply { isDaemon = true } }
    private val workers: ExecutorService =
        Executors.newFixedThreadPool(
            parallelSources.coerceAtLeast(1),
        ) { Thread(it, "manga-chapter-check-source").apply { isDaemon = true } }

    @Volatile private var closed = false

    init {
        store.interruptRunning(now())
        planUnscheduled()
    }

    /**
     * Works admitted before admission planned their first check get it planned once here, from
     * their durable list and without querying any source, so every work has a forecast.
     */
    private fun planUnscheduled() {
        val missing = store.schedules().values.filter { it.mode != CheckIntervalMode.DISABLED && it.nextCheckAt == null }
        if (missing.isEmpty()) return
        val entries = sources.libraryEntries(missing.map { it.libraryId })
        missing.forEach { schedule -> entries[schedule.libraryId]?.let { store.saveSchedule(planned(it, schedule)) } }
    }

    fun settings(): ChapterCheckSettings = store.settings()

    fun saveSettings(value: ChapterCheckSettings): ChapterCheckSettings = store.saveSettings(value)

    /** When the next scheduled run starts, or null while the schedule is off. */
    fun nextScheduledAt(): Long? {
        val hours = store.settings().intervalHours ?: return null
        val last = store.lastScheduledAt() ?: return now()
        return last + hours * HOUR
    }

    fun running(): ChapterCheckRun? = store.running()

    fun latest(): ChapterCheckRun? = store.latestFinished()

    fun schedule(libraryId: String): WorkCheckSchedule = store.schedule(libraryId)

    /** Fixes, turns off or returns to the computed interval of one work. */
    fun saveMode(
        libraryId: String,
        mode: CheckIntervalMode,
        fixedDays: Int?,
    ): WorkCheckSchedule {
        val entry = sources.libraryMembershipById(libraryId) ?: throw AutomationFailure(AutomationFailure.LIBRARY_NOT_FOUND)
        val current = store.schedule(libraryId)
        val changed = WorkCheckSchedule(libraryId, mode, fixedDays.takeIf { mode == CheckIntervalMode.FIXED })
        return store.saveSchedule(planned(entry, changed.copy(intervalDays = current.intervalDays)))
    }

    /** Starts the scheduled run when it is due. */
    @Synchronized
    fun tick() {
        if (closed) return
        val next = nextScheduledAt() ?: return
        if (now() < next || store.running() != null) return
        start(DiscoveryOrigin.SCHEDULED, null)
    }

    /** Starts a manual run of the whole library ([libraryId] null) or of one work. */
    @Synchronized
    fun startManual(libraryId: String? = null): ChapterCheckRun {
        if (libraryId != null) sources.libraryMembershipById(libraryId) ?: throw AutomationFailure(AutomationFailure.LIBRARY_NOT_FOUND)
        return start(DiscoveryOrigin.MANUAL, libraryId) ?: throw AutomationFailure(AutomationFailure.CHECK_ALREADY_RUNNING)
    }

    private fun start(
        origin: DiscoveryOrigin,
        libraryId: String?,
    ): ChapterCheckRun? {
        val run = store.start(newId(), origin, libraryId, now()) ?: return null
        runner.submit { execute(run) }
        return run
    }

    private fun execute(run: ChapterCheckRun) {
        // A running round keeps the runner alive between the checks of its works.
        leases.hold(RunnerLeaseKind.CHAPTER_CHECK, run.id)
        try {
            val selected = select(run)
            val bySource = selected.groupBy { checkNotNull(it.binding).sourceId }
            val futures = bySource.values.map { works -> workers.submit { checkSource(run, works) } }
            futures.forEach { it.get() }
            store.finish(run.id, if (closed) CheckRunState.INTERRUPTED else CheckRunState.COMPLETED, now())
        } catch (_: Throwable) {
            store.finish(run.id, CheckRunState.INTERRUPTED, now())
        } finally {
            leases.release(RunnerLeaseKind.CHAPTER_CHECK, run.id)
        }
    }

    /**
     * The works a run checks: linked to a ready source and inside the check's category rule. A
     * scheduled run also skips works completed at the source, works with checks turned off and
     * works not due yet; a manual library run checks every eligible work; a work run its work.
     */
    private fun select(run: ChapterCheckRun): List<LibraryEntry> {
        val entries = sources.library().filter { it.binding != null }
        if (run.libraryId != null) return entries.filter { it.libraryId == run.libraryId }
        val rule = categories.rule(CategoryUse.CHECK.key)
        val memberships = categories.memberships()
        val schedules = store.schedules()
        val window = ChapterIntervalBusinessService.window(ZonedDateTime.ofInstant(Instant.ofEpochMilli(now()), zone))
        val readable = mutableMapOf<String, Boolean>()
        return entries
            .filter { rule.admits(memberships[it.libraryId].orEmpty()) }
            .filter { entry ->
                val sourceId = checkNotNull(entry.binding).sourceId
                readable.getOrPut(sourceId) { sources.readable(sourceId) }
            }.filter { run.origin == DiscoveryOrigin.MANUAL || !it.snapshot.details.manga.completed }
            .filter {
                val schedule = schedules[it.libraryId] ?: WorkCheckSchedule(it.libraryId)
                val due = schedule.nextCheckAt
                when {
                    schedule.mode == CheckIntervalMode.DISABLED -> run.origin == DiscoveryOrigin.MANUAL
                    run.origin == DiscoveryOrigin.MANUAL -> true
                    else -> due == null || due <= window.last
                }
            }.sortedWith(
                compareBy<LibraryEntry> { schedules[it.libraryId]?.nextCheckAt ?: Long.MIN_VALUE }
                    .thenBy { it.snapshot.details.manga.title },
            )
    }

    /** Checks the works of one source in sequence; an intervention skips the rest of them. */
    private fun checkSource(
        run: ChapterCheckRun,
        works: List<LibraryEntry>,
    ) {
        val discoveries = mutableListOf<ChapterDiscovery>()
        var blocked: String? = null
        for (entry in works) {
            if (closed) break
            val sourceId = checkNotNull(entry.binding).sourceId
            val title = entry.snapshot.details.manga.title
            if (blocked != null) {
                store.record(run.id, ChapterCheckItem(entry.libraryId, title, sourceId, CheckOutcome.SKIPPED, blocked, at = now()))
                continue
            }
            log.within(mapOf("source" to sourceId, "check" to run.id)) {
                blocked = checkWork(run, entry, sourceId, title, discoveries)
            }
        }
        if (discoveries.isNotEmpty()) runCatching { sourceFinished(discoveries) }
    }

    /** Checks one work; answers the reason that skips the rest of its source, if any. */
    private fun checkWork(
        run: ChapterCheckRun,
        entry: LibraryEntry,
        sourceId: String,
        title: String,
        discoveries: MutableList<ChapterDiscovery>,
    ): String? {
        try {
            val discovery = sources.checkLibraryEntry(entry.libraryId, run.origin, run.id)
            discovery?.let(discoveries::add)
            reschedule(entry.libraryId)
            store.record(
                run.id,
                ChapterCheckItem(
                    entry.libraryId,
                    title,
                    sourceId,
                    CheckOutcome.CHECKED,
                    discovered = discovery?.chapters?.size ?: 0,
                    at = now(),
                ),
            )
        } catch (failure: SourceFailure) {
            if (failure.code in BLOCKING || failure.work?.state == SourceWorkState.WAITING) {
                val reason =
                    when (failure.code) {
                        SERVER_BLOCKED, CHALLENGE_SOLVER_TIMEOUT -> failure.code
                        else -> INTERVENTION_REQUIRED
                    }
                store.record(run.id, ChapterCheckItem(entry.libraryId, title, sourceId, CheckOutcome.SKIPPED, reason, at = now()))
                log.warn("Chapter check stopped by $reason; skipping the rest of the source")
                return reason
            }
            store.record(run.id, ChapterCheckItem(entry.libraryId, title, sourceId, CheckOutcome.FAILED, failure.code, at = now()))
            log.warn("Chapter check failed code=${failure.code}")
        } catch (_: RuntimeException) {
            store.record(run.id, ChapterCheckItem(entry.libraryId, title, sourceId, CheckOutcome.FAILED, UNEXPECTED, at = now()))
            log.warn("Chapter check failed code=$UNEXPECTED")
        }
        return null
    }

    /** After a check, the work's interval is computed again from its durable list. */
    private fun reschedule(libraryId: String) {
        val entry = sources.libraryMembershipById(libraryId) ?: return
        store.saveSchedule(planned(entry, store.schedule(libraryId)))
    }

    private fun planned(
        entry: LibraryEntry,
        schedule: WorkCheckSchedule,
    ): WorkCheckSchedule = ChapterIntervalBusinessService.plan(schedule, entry.chapters, Instant.ofEpochMilli(now()).atZone(zone))

    @Synchronized
    override fun close() {
        closed = true
        runner.shutdownNow()
        workers.shutdownNow()
        runner.awaitTermination(5, TimeUnit.SECONDS)
        workers.awaitTermination(5, TimeUnit.SECONDS)
    }

    private companion object {
        const val HOUR = 3_600_000L
        const val INTERVENTION_REQUIRED = "INTERVENTION_REQUIRED"
        const val SERVER_BLOCKED = "SERVER_BLOCKED"
        const val CHALLENGE_SOLVER_TIMEOUT = "CHALLENGE_SOLVER_TIMEOUT"

        /**
         * Failures that mean the source needs a human (or a solver) before it answers again, or that it refuses the
         * server for now.
         */
        val BLOCKING = setOf(INTERVENTION_REQUIRED, "CHALLENGE", CHALLENGE_SOLVER_TIMEOUT, SERVER_BLOCKED)
        const val UNEXPECTED = "UNEXPECTED_FAILURE"
    }
}
