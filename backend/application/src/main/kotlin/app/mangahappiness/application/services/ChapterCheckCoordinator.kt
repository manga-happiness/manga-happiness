package app.mangahappiness.application.services

import app.mangahappiness.application.AutomationFailure
import app.mangahappiness.application.RunnerLeases
import app.mangahappiness.application.SourceFailure
import app.mangahappiness.application.WorkLog
import app.mangahappiness.application.models.CheckAttempt
import app.mangahappiness.application.models.RunnerLeaseKind
import app.mangahappiness.application.models.SourceWorkState
import app.mangahappiness.application.stores.CategoryStore
import app.mangahappiness.application.stores.ChapterCheckStore
import app.mangahappiness.domain.models.library.CategoryUse
import app.mangahappiness.domain.models.library.ChapterCheckItem
import app.mangahappiness.domain.models.library.ChapterCheckItemPage
import app.mangahappiness.domain.models.library.ChapterCheckRun
import app.mangahappiness.domain.models.library.ChapterCheckSettings
import app.mangahappiness.domain.models.library.ChapterDiscovery
import app.mangahappiness.domain.models.library.CheckIntervalMode
import app.mangahappiness.domain.models.library.CheckOutcome
import app.mangahappiness.domain.models.library.CheckRunScope
import app.mangahappiness.domain.models.library.CheckRunState
import app.mangahappiness.domain.models.library.CheckSkipReason
import app.mangahappiness.domain.models.library.DiscoveryOrigin
import app.mangahappiness.domain.models.library.LibraryEntry
import app.mangahappiness.domain.models.library.WorkCheckSchedule
import app.mangahappiness.domain.models.library.WorkReadingSummary
import app.mangahappiness.domain.services.ChapterCheckSelectionBusinessService
import app.mangahappiness.domain.services.ChapterIntervalBusinessService
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.UUID
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Automatic and manual chapter checks of library works. Automatic runs fire on the cron of the
 * settings: each cron time is attended once, several times missed while the server was down make
 * one run, and a time that comes during another run waits as one pending run. A library run (the
 * automatic one or **Verificar agora**) checks only the works the selection admits, persisted as
 * pending items before it starts so an automatic run interrupted by a restart resumes with the works
 * it had not checked. A run of one work, or of works that failed before, ignores every rule. Works of
 * one source are checked in sequence and up to [parallelSources] sources at once; a source that needs a
 * human intervention is skipped for the rest of the run. The work that met the block is skipped only
 * while a person can still solve its verification, and failed otherwise. When the works of a source are
 * done, [sourceFinished] receives the discoveries they produced.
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

    /** When the latest automatic run started in this process, so two never start closer than the minimum. */
    @Volatile private var lastAutomaticStart: Long? = null

    init {
        planUnscheduled()
        store.recoverRunning(now())?.let(::resume)
    }

    /**
     * Works admitted before admission planned their forecast get it planned once here, from their
     * durable list and without querying any source, so every work has a predicted date.
     */
    private fun planUnscheduled() {
        val missing = store.schedules().values.filter { it.mode != CheckIntervalMode.DISABLED && it.predictedDate == null }
        if (missing.isEmpty()) return
        val entries = sources.libraryEntries(missing.map { it.libraryId })
        missing.forEach { schedule -> entries[schedule.libraryId]?.let { store.saveSchedule(planned(it, schedule)) } }
    }

    fun settings(): ChapterCheckSettings = store.settings()

    /**
     * Saves [value]. A new expression, or the updates turned back on, starts counting from the cron
     * time before now, so saving never fires a run by itself.
     */
    fun saveSettings(value: ChapterCheckSettings): ChapterCheckSettings {
        val current = store.settings()
        val restarted = value.enabled && (!current.enabled || value.expression != current.expression)
        val anchor =
            if (restarted) {
                value.expression
                    .previous(at(now()))
                    ?.toInstant()
                    ?.toEpochMilli() ?: now()
            } else {
                null
            }
        return store.saveSettings(value, anchor)
    }

    /** When the next automatic run starts: now while one is pending, null while the updates are off. */
    fun nextScheduledAt(): Long? = nextFires(1).firstOrNull()

    /** The next [count] times automatic runs start, the pending one first; empty while the updates are off. */
    fun nextFires(count: Int = 3): List<Long> {
        val settings = store.settings()
        if (!settings.enabled) return emptyList()
        val fires = mutableListOf<Long>()
        if (store.firePending() || due(settings)) fires += now()
        var cursor = at(now())
        while (fires.size < count) {
            cursor = settings.expression.next(cursor) ?: break
            fires += cursor.toInstant().toEpochMilli()
        }
        return fires
    }

    fun running(): ChapterCheckRun? = store.running()

    fun latest(): ChapterCheckRun? = store.latestFinished()

    /** A page of the works of [runId] in check order, or null for an unknown run. */
    fun items(
        runId: String,
        cursor: String?,
        limit: Int,
    ): ChapterCheckItemPage? = store.items(runId, cursor, limit.coerceIn(1, MAX_PAGE))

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

    /** Attends a cron time that came and starts the automatic run when nothing else runs. */
    @Synchronized
    fun tick() {
        if (closed) return
        val settings = store.settings()
        var pending = store.firePending()
        if (!settings.enabled) {
            if (pending) store.markFired(null, false)
            return
        }
        val slot =
            settings.expression
                .previous(at(now()))
                ?.toInstant()
                ?.toEpochMilli()
        val last = store.lastFireSlot()
        if (slot != null && (last == null || slot > last)) {
            store.markFired(slot, true)
            pending = true
        }
        if (!pending || store.running() != null) return
        val previous = lastAutomaticStart
        if (previous != null && now() - previous < ChapterCheckSettings.MIN_GAP_MINUTES * MINUTE) return
        if (start(DiscoveryOrigin.SCHEDULED, null) != null) {
            lastAutomaticStart = now()
            store.markFired(null, false)
        }
    }

    /** Starts a manual run of the library with the automatic selection ([libraryId] null) or of one work, ignoring every rule. */
    @Synchronized
    fun startManual(libraryId: String? = null): ChapterCheckRun {
        if (libraryId != null) sources.libraryMembershipById(libraryId) ?: throw AutomationFailure(AutomationFailure.LIBRARY_NOT_FOUND)
        return start(DiscoveryOrigin.MANUAL, libraryId) ?: throw AutomationFailure(AutomationFailure.CHECK_ALREADY_RUNNING)
    }

    /** Starts a manual run of just [libraryIds], in that order, ignoring every rule; works without a linked source stay out. */
    @Synchronized
    fun startRetry(libraryIds: List<String>): ChapterCheckRun {
        if (store.running() != null) throw AutomationFailure(AutomationFailure.CHECK_ALREADY_RUNNING)
        val entries = sources.libraryEntries(libraryIds)
        val works = libraryIds.distinct().mapNotNull(entries::get).filter { it.binding != null }
        if (works.isEmpty()) throw AutomationFailure(AutomationFailure.NOTHING_TO_RETRY)
        return start(DiscoveryOrigin.MANUAL, null, Selection(works), CheckRunScope.RETRY)
            ?: throw AutomationFailure(AutomationFailure.CHECK_ALREADY_RUNNING)
    }

    private fun start(
        origin: DiscoveryOrigin,
        libraryId: String?,
    ): ChapterCheckRun? {
        if (store.running() != null) return null
        return if (libraryId != null) {
            start(origin, libraryId, Selection(work(libraryId)), CheckRunScope.WORK)
        } else {
            start(origin, null, select(), CheckRunScope.LIBRARY)
        }
    }

    private fun start(
        origin: DiscoveryOrigin,
        libraryId: String?,
        selection: Selection,
        scope: CheckRunScope,
    ): ChapterCheckRun? {
        val works = selection.works
        val at = now()
        val planned =
            works.map {
                ChapterCheckItem(
                    it.libraryId,
                    it.snapshot.details.manga.title,
                    checkNotNull(it.binding).sourceId,
                    CheckOutcome.PENDING,
                    at = at,
                )
            }
        val run = store.start(newId(), origin, libraryId, at, planned, scope) ?: return null
        log.within(mapOf("check" to run.id)) {
            when (scope) {
                CheckRunScope.WORK -> {
                    log.info("Chapter check run started origin=${origin.name} scope=work library=$libraryId works=${works.size}")
                }

                CheckRunScope.RETRY -> {
                    log.info("Chapter check run started origin=${origin.name} scope=retry works=${works.size}")
                }

                CheckRunScope.LIBRARY -> {
                    log.info(
                        "Chapter check run started origin=${origin.name} scope=library works=${works.size} " +
                            "leftOut=${selection.leftOut.size} notDue=${selection.notDue} disabled=${selection.disabled}",
                    )
                }
            }
        }
        selection.leftOut.forEach { (entry, reason) ->
            log.within(mapOf("source" to entry.canonicalSourceId, "check" to run.id)) {
                log.info("Chapter check left out library=${entry.libraryId} filter=${reason.name}")
            }
        }
        runner.submit { execute(run, works) }
        return run
    }

    /** Resumes an automatic run a restart interrupted, with the works it had not checked. */
    private fun resume(run: ChapterCheckRun) {
        val pending = store.pendingWorks(run.id)
        val entries = sources.libraryEntries(pending)
        val works = pending.mapNotNull { entries[it]?.takeIf { entry -> entry.binding != null } }
        log.within(mapOf("check" to run.id)) {
            log.info("Chapter check run resumed origin=${run.origin.name} works=${works.size}")
            (pending.toSet() - works.map { it.libraryId }.toSet()).forEach { gone ->
                store.record(run.id, ChapterCheckItem(gone, gone, UNKNOWN_SOURCE, CheckOutcome.FAILED, LIBRARY_NOT_FOUND, at = now()))
                log.warn("Chapter check work failed library=$gone code=$LIBRARY_NOT_FOUND")
            }
        }
        runner.submit { execute(run, works) }
    }

    private fun execute(
        run: ChapterCheckRun,
        works: List<LibraryEntry>,
    ) {
        // A running round keeps the runner alive between the checks of its works.
        leases.hold(RunnerLeaseKind.CHAPTER_CHECK, run.id)
        try {
            val bySource = works.groupBy { checkNotNull(it.binding).sourceId }
            val futures = bySource.values.map { group -> workers.submit { checkSource(run, group) } }
            futures.forEach { it.get() }
            if (closed) {
                stopped(run)
            } else {
                store.finish(run.id, CheckRunState.COMPLETED, now())
                finished(run)
            }
        } catch (_: Throwable) {
            // Closing for a restart leaves an automatic run running so the next start resumes it.
            if (closed) {
                stopped(run)
            } else {
                store.finish(run.id, CheckRunState.INTERRUPTED, now())
                finished(run)
            }
        } finally {
            leases.release(RunnerLeaseKind.CHAPTER_CHECK, run.id)
        }
    }

    /** Logs how [run] ended, with how many of its works ended in each outcome. */
    private fun finished(run: ChapterCheckRun) {
        val ended = store.latestFinished()?.takeIf { it.id == run.id } ?: return
        val counts = ended.counts
        log.within(mapOf("check" to run.id)) {
            log.info(
                "Chapter check run finished origin=${run.origin.name} state=${ended.state.name} works=${counts.total} " +
                    "checked=${counts.checked} withNews=${counts.withNews} failed=${counts.failed} skipped=${counts.skipped} " +
                    "pending=${counts.pending}",
            )
        }
    }

    /** Logs a run the server stopped: an automatic one resumes at the next start, a manual one ends interrupted. */
    private fun stopped(run: ChapterCheckRun) {
        if (run.origin != DiscoveryOrigin.SCHEDULED) store.finish(run.id, CheckRunState.INTERRUPTED, now())
        log.within(mapOf("check" to run.id)) {
            if (run.origin == DiscoveryOrigin.SCHEDULED) {
                log.info("Chapter check run stopped by the server; it resumes at the next start")
            } else {
                log.info("Chapter check run stopped by the server state=${CheckRunState.INTERRUPTED.name}")
            }
        }
    }

    /**
     * The works of a run and, for a library run, why the others stay out: the due works a filter
     * left out, each with its reason, and how many were not due yet or had their checks off.
     */
    private data class Selection(
        val works: List<LibraryEntry>,
        val leftOut: List<Pair<LibraryEntry, CheckSkipReason>> = emptyList(),
        val notDue: Int = 0,
        val disabled: Int = 0,
    )

    /** The one work of a forced run, whatever its schedule, status or categories. */
    private fun work(libraryId: String): List<LibraryEntry> = sources.library().filter { it.libraryId == libraryId && it.binding != null }

    /**
     * The works of a library run: due, linked to a ready source, inside the check's category rule
     * and not skipped by status or reading, the earliest forecast first. A due work a filter leaves
     * out is reported with its reason; works not due or with checks off are only counted.
     */
    private fun select(): Selection {
        val settings = store.settings()
        val today = LocalDate.ofInstant(Instant.ofEpochMilli(now()), zone)
        val rule = categories.rule(CategoryUse.CHECK.key)
        val memberships = categories.memberships()
        val schedules = store.schedules()
        val readable = mutableMapOf<String, Boolean>()

        fun schedule(entry: LibraryEntry) = schedules[entry.libraryId] ?: WorkCheckSchedule(entry.libraryId)
        val (due, waiting) =
            sources
                .library()
                .filter { it.binding != null }
                .partition { ChapterIntervalBusinessService.eligible(schedule(it), today) }
        val disabled = waiting.count { schedule(it).mode == CheckIntervalMode.DISABLED }
        val leftOut = mutableListOf<Pair<LibraryEntry, CheckSkipReason>>()
        val candidates =
            due.filter { entry ->
                val sourceId = checkNotNull(entry.binding).sourceId
                val reason =
                    when {
                        !readable.getOrPut(sourceId) { sources.readable(sourceId) } -> CheckSkipReason.SOURCE_NOT_READY
                        !rule.admits(memberships[entry.libraryId].orEmpty()) -> CheckSkipReason.CATEGORY
                        else -> null
                    }
                reason?.let { leftOut += entry to it }
                reason == null
            }
        val reading =
            if (settings.skipUnread || settings.skipNotStarted) store.readingSummaries(candidates.map { it.libraryId }) else emptyMap()
        val works =
            candidates
                .filter { entry ->
                    val reason =
                        ChapterCheckSelectionBusinessService.skipReason(
                            schedule(entry),
                            entry.snapshot.details.manga.status,
                            reading[entry.libraryId] ?: WorkReadingSummary.NONE,
                            settings,
                            today,
                        )
                    reason?.let { leftOut += entry to it }
                    reason == null
                }.sortedWith(
                    compareBy<LibraryEntry> { schedules[it.libraryId]?.predictedDate }
                        .thenBy { it.snapshot.details.manga.title },
                )
        return Selection(works, leftOut, waiting.size - disabled, disabled)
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
                log.within(mapOf("source" to sourceId, "check" to run.id)) {
                    log.info("Chapter check work skipped library=${entry.libraryId} reason=$blocked")
                }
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
        // The binding is read again at the query, so a work migrated since the run was planned keeps its failure.
        val startedAt = now()
        val bindingRevision = sources.libraryMembershipById(entry.libraryId)?.bindingRevision ?: entry.bindingRevision
        try {
            val discovery = sources.checkLibraryEntry(entry.libraryId, run.origin, run.id)
            discovery?.let(discoveries::add)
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
            log.info("Chapter check work checked library=${entry.libraryId} discovered=${discovery?.chapters?.size ?: 0}")
        } catch (failure: SourceFailure) {
            val attempt = CheckAttempt(startedAt, bindingRevision)
            val waiting = failure.work?.takeIf { it.state == SourceWorkState.WAITING }?.interventionId
            val blocked = failure.code in BLOCKING || failure.work?.state == SourceWorkState.WAITING
            // What skips the rest of the source, and this work too while a person can solve its verification.
            val reason =
                when (failure.code) {
                    SERVER_BLOCKED, CHALLENGE_SOLVER_TIMEOUT, SOURCE_LIMITED -> failure.code
                    else -> INTERVENTION_REQUIRED
                }
            if (waiting != null) {
                store.record(
                    run.id,
                    ChapterCheckItem(entry.libraryId, title, sourceId, CheckOutcome.SKIPPED, reason, at = now()),
                    attempt.copy(waitingInterventionId = waiting),
                )
                log.warn("Chapter check work skipped library=${entry.libraryId} reason=$reason; skipping the rest of the source")
                return reason
            }
            val status = (failure.work?.httpStatus ?: failure.httpStatus).takeIf { failure.code == HTTP_ERROR }
            store.record(
                run.id,
                ChapterCheckItem(
                    entry.libraryId,
                    title,
                    sourceId,
                    CheckOutcome.FAILED,
                    failure.code,
                    at = now(),
                    httpStatus = status,
                ),
                attempt,
            )
            log.warn(
                "Chapter check work failed library=${entry.libraryId} code=${failure.code}${status?.let { " status=$it" }.orEmpty()}" +
                    if (blocked) "; skipping the rest of the source" else "",
            )
            if (blocked) return reason
        } catch (_: RuntimeException) {
            store.record(
                run.id,
                ChapterCheckItem(entry.libraryId, title, sourceId, CheckOutcome.FAILED, UNEXPECTED, at = now()),
                CheckAttempt(startedAt, bindingRevision),
            )
            log.warn("Chapter check work failed library=${entry.libraryId} code=$UNEXPECTED")
        }
        return null
    }

    /** Whether a cron time came that was not attended yet. */
    private fun due(settings: ChapterCheckSettings): Boolean {
        val slot =
            settings.expression
                .previous(at(now()))
                ?.toInstant()
                ?.toEpochMilli() ?: return false
        val last = store.lastFireSlot()
        return last == null || slot > last
    }

    private fun at(instant: Long): ZonedDateTime = Instant.ofEpochMilli(instant).atZone(zone)

    private fun planned(
        entry: LibraryEntry,
        schedule: WorkCheckSchedule,
    ): WorkCheckSchedule = ChapterIntervalBusinessService.plan(schedule, entry.chapters, zone)

    @Synchronized
    override fun close() {
        closed = true
        runner.shutdownNow()
        workers.shutdownNow()
        runner.awaitTermination(5, TimeUnit.SECONDS)
        workers.awaitTermination(5, TimeUnit.SECONDS)
    }

    private companion object {
        const val MINUTE = 60_000L
        const val MAX_PAGE = 200
        const val INTERVENTION_REQUIRED = "INTERVENTION_REQUIRED"
        const val SERVER_BLOCKED = "SERVER_BLOCKED"
        const val CHALLENGE_SOLVER_TIMEOUT = "CHALLENGE_SOLVER_TIMEOUT"
        const val SOURCE_LIMITED = "SOURCE_LIMITED"
        const val HTTP_ERROR = "HTTP_ERROR"
        const val LIBRARY_NOT_FOUND = "LIBRARY_NOT_FOUND"
        const val UNKNOWN_SOURCE = "unknown"

        /**
         * Failures that mean the source needs a human (or a solver) before it answers again, or that it refuses the
         * server or makes it wait for now.
         */
        val BLOCKING = setOf(INTERVENTION_REQUIRED, "CHALLENGE", CHALLENGE_SOLVER_TIMEOUT, SERVER_BLOCKED, SOURCE_LIMITED)
        const val UNEXPECTED = "UNEXPECTED_FAILURE"
    }
}
