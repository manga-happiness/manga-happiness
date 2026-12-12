package app.mangahappiness.infrastructure.storage

import app.mangahappiness.application.FileFailure
import app.mangahappiness.application.models.ChapterMaintenanceProgress
import app.mangahappiness.application.models.ChapterOperationResult
import app.mangahappiness.application.ports.ChapterMaintenanceOperation
import app.mangahappiness.application.services.ChapterMaintenanceAdministration
import app.mangahappiness.application.services.ChapterMaintenanceService
import app.mangahappiness.application.stores.ChapterMaintenanceStore
import app.mangahappiness.domain.models.download.DownloadedChapter
import app.mangahappiness.domain.models.maintenance.ChapterMaintenanceItem
import app.mangahappiness.domain.models.maintenance.ChapterMaintenanceKind
import app.mangahappiness.domain.models.maintenance.ChapterMaintenanceOutcome
import app.mangahappiness.domain.models.maintenance.ChapterMaintenanceRun
import app.mangahappiness.domain.models.maintenance.ChapterMaintenanceState
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.IOException
import java.io.UncheckedIOException
import java.nio.file.Path
import java.util.concurrent.atomic.AtomicBoolean

/**
 * The maintenance loop with a fake operation over the real store: outcomes and their log lines, the
 * chapter in progress, cancellation, a stop of the process, unexpected failures and a kind without
 * an operation.
 */
@WithPersistence
class ChapterMaintenanceServiceTest {
    @TempDir lateinit var directory: Path

    /** An operation that runs [behaviour] for each chapter after reporting [files] files one by one. */
    private class FakeOperation(
        private val files: Int = 2,
        private val behaviour: (chapter: DownloadedChapter, cancelled: () -> Boolean) -> ChapterOperationResult,
    ) : ChapterMaintenanceOperation {
        override val label = "Fake maintenance"
        val applied = mutableListOf<String>()

        override fun apply(
            run: ChapterMaintenanceRun,
            chapter: DownloadedChapter,
            progress: (done: Int, total: Int) -> Unit,
            cancelled: () -> Boolean,
        ): ChapterOperationResult {
            applied += chapter.id
            (1..files).forEach { progress(it, files) }
            return behaviour(chapter, cancelled)
        }
    }

    private inner class Context(
        operation: ChapterMaintenanceOperation?,
        wrap: (ChapterMaintenanceStore) -> ChapterMaintenanceStore = { it },
    ) {
        val database = PersistenceFixture(directory.resolve("loop.sqlite"))
        val repositories = BusinessRepositories(database)
        val store = database.bean<ChapterMaintenanceStore>()
        val log = ImageFormatOperationTest.RecordingLog()
        val service =
            ChapterMaintenanceService(
                wrap(store),
                repositories,
                listOfNotNull(operation?.let { ChapterMaintenanceKind.CONTAINER to it }).toMap(),
                { false },
                log,
                { 1_000 },
                processingPollMillis = 5,
            )
        val administration = ChapterMaintenanceAdministration(store, service)

        init {
            (1..3).forEach {
                repositories.register(
                    DownloadedOutputs.chapter("d$it", "library/w/c$it", chapterId = "c$it").copy(fileCount = 2),
                )
            }
        }

        fun start(): ChapterMaintenanceRun = administration.startContainer("CBZ", emptyList(), "admin")

        fun run(): ChapterMaintenanceRun = checkNotNull(store.current(ChapterMaintenanceKind.CONTAINER))

        fun outcomes(): List<ChapterMaintenanceItem> = store.items(run().id)
    }

    private fun changed() = ChapterOperationResult.Changed(100, 120, 2, "converted from FOLDER to CBZ, 2 files")

    @Test
    fun `each chapter ends with the operation's outcome and one log line per changed or failed chapter`() {
        val operation =
            FakeOperation { chapter, _ ->
                when (chapter.id) {
                    "d1" -> changed()
                    "d2" -> ChapterOperationResult.Unchanged
                    else -> throw FileFailure("TARGET_OCCUPIED")
                }
            }
        val context = Context(operation)
        context.start()
        context.service.runActive { false }

        val run = context.run()
        assertEquals(ChapterMaintenanceState.COMPLETED, run.state)
        assertEquals(listOf(1, 1, 1, 0), listOf(run.converted, run.already, run.failed, run.remaining))
        assertEquals(
            listOf(
                ChapterMaintenanceItem("d1", 0, ChapterMaintenanceOutcome.CONVERTED),
                ChapterMaintenanceItem("d2", 1, ChapterMaintenanceOutcome.ALREADY),
                ChapterMaintenanceItem("d3", 2, ChapterMaintenanceOutcome.FAILED, "TARGET_OCCUPIED"),
            ),
            context.outcomes(),
        )
        assertEquals(
            listOf(
                "INFO" to
                    "Fake maintenance: download d1 (work \"Work\", chapter \"Chapter\") converted from FOLDER to CBZ, 2 files, 100 -> 120 bytes",
                "WARN" to
                    "Fake maintenance: download d3 (work \"Work\", chapter \"Chapter\") kept its original output, code TARGET_OCCUPIED",
            ),
            context.log.records.toList(),
        )
        // One change per chapter start, per reported file and per chapter end.
        assertEquals(3L * (1 + 2 + 1), context.service.progressChanges())
        assertNull(context.service.progress())
    }

    @Test
    fun `the chapter in progress follows the files the operation reports`() {
        lateinit var context: Context
        val seen = mutableListOf<ChapterMaintenanceProgress?>()
        val operation =
            object : ChapterMaintenanceOperation {
                override val label = "Observed"

                override fun apply(
                    run: ChapterMaintenanceRun,
                    chapter: DownloadedChapter,
                    progress: (done: Int, total: Int) -> Unit,
                    cancelled: () -> Boolean,
                ): ChapterOperationResult {
                    seen += context.service.progress()
                    progress(1, 5)
                    seen += context.service.progress()
                    return ChapterOperationResult.Unchanged
                }
            }
        context = Context(operation)
        val run = context.start()
        context.service.runActive { false }
        val expected =
            listOf("d1", "d2", "d3").flatMap { id ->
                // The record's count stands in until the operation reports the manifest's.
                listOf(
                    ChapterMaintenanceProgress(run.id, id, "Work", "Chapter", 0, 2),
                    ChapterMaintenanceProgress(run.id, id, "Work", "Chapter", 1, 5),
                )
            }
        assertEquals(expected, seen)
        assertNull(context.service.progress())
    }

    @Test
    fun `Cancel in the middle - the chapter in progress stays pending and the run ends cancelled without a failure`() {
        lateinit var context: Context
        val operation =
            FakeOperation { chapter, cancelled ->
                if (chapter.id == "d2") {
                    context.administration.cancel()
                    check(cancelled()) { "the cancellation reaches the chapter in progress" }
                    throw FileFailure("CANCELLED")
                }
                changed()
            }
        context = Context(operation)
        context.start()
        context.service.runActive { false }

        val run = context.run()
        assertEquals(ChapterMaintenanceState.CANCELLED, run.state)
        assertEquals(listOf(1, 0, 0, 2), listOf(run.converted, run.already, run.failed, run.remaining))
        assertEquals(
            listOf(ChapterMaintenanceOutcome.CONVERTED, ChapterMaintenanceOutcome.PENDING, ChapterMaintenanceOutcome.PENDING),
            context.outcomes().map { it.outcome },
        )
        assertEquals(listOf("d1", "d2"), operation.applied)
        assertTrue(context.log.of("WARN").isEmpty(), "a cancelled chapter is not a failure")
        assertNull(context.service.progress())
    }

    @Test
    fun `a stop leaves the run running with the chapter in progress pending, and the next run resumes from it`() {
        val stopping = AtomicBoolean(false)
        val stopped = AtomicBoolean(false)
        val operation =
            FakeOperation { chapter, cancelled ->
                if (chapter.id == "d2" && stopped.compareAndSet(false, true)) {
                    stopping.set(true)
                    check(cancelled()) { "a stop interrupts the chapter in progress" }
                    throw UncheckedIOException(IOException("interrupted"))
                }
                changed()
            }
        val context = Context(operation)
        context.start()
        context.service.runActive(stopping::get)

        assertEquals(ChapterMaintenanceState.RUNNING, context.run().state)
        assertEquals(
            listOf(ChapterMaintenanceOutcome.CONVERTED, ChapterMaintenanceOutcome.PENDING, ChapterMaintenanceOutcome.PENDING),
            context.outcomes().map { it.outcome },
        )
        assertTrue(context.log.of("WARN").isEmpty(), "a stopped chapter is not a failure")
        assertNull(context.service.progress())

        stopping.set(false)
        context.service.runActive(stopping::get)
        assertEquals(ChapterMaintenanceState.COMPLETED, context.run().state)
        assertEquals(3, context.run().converted)
        assertEquals(listOf("d1", "d2", "d2", "d3"), operation.applied)
    }

    @Test
    fun `an unexpected failure of a chapter fails only that chapter, with a generic or storage code`() {
        val operation =
            FakeOperation { chapter, _ ->
                when (chapter.id) {
                    "d1" -> throw IllegalStateException("bug")
                    "d2" -> throw IOException("disk full")
                    else -> changed()
                }
            }
        val context = Context(operation)
        context.start()
        context.service.runActive { false }

        val run = context.run()
        assertEquals(ChapterMaintenanceState.COMPLETED, run.state)
        assertEquals(
            listOf(ChapterMaintenanceService.CONVERSION_FAILED, ChapterMaintenanceService.STORAGE_UNAVAILABLE, null),
            context.outcomes().map { it.code },
        )
        assertEquals(2, context.log.of("WARN").size)
        assertTrue(context.log.records.none { "bug" in it.second || "disk full" in it.second }, "no exception text in the log")
    }

    @Test
    fun `an unexpected error outside a chapter ends the run failed`() {
        val operation = FakeOperation { chapter, _ -> changed() }
        val context =
            Context(operation) { store ->
                object : ChapterMaintenanceStore by store {
                    override fun nextPending(runId: String): ChapterMaintenanceItem? =
                        if (store.items(runId).count { it.outcome == ChapterMaintenanceOutcome.PENDING } == 2) {
                            throw IllegalStateException("database gone")
                        } else {
                            store.nextPending(runId)
                        }
                }
            }
        context.start()
        context.service.runActive { false }

        val run = context.run()
        assertEquals(ChapterMaintenanceState.FAILED, run.state)
        assertEquals(listOf(1, 0, 0, 2), listOf(run.converted, run.already, run.failed, run.remaining))
        val warning = context.log.of("WARN").single()
        assertTrue("stopped by an unexpected error: IllegalStateException" in warning, warning)
    }

    @Test
    fun `a run whose kind has no operation ends failed with one warning and touches no chapter`() {
        val context = Context(operation = null)
        context.start()
        context.service.runActive { false }

        val run = context.run()
        assertEquals(ChapterMaintenanceState.FAILED, run.state)
        assertEquals(3, run.remaining)
        assertTrue(context.outcomes().all { it.outcome == ChapterMaintenanceOutcome.PENDING })
        val warning = context.log.of("WARN").single()
        assertTrue("CONTAINER" in warning && "no operation" in warning, warning)
        assertNull(context.store.active())
    }
}
