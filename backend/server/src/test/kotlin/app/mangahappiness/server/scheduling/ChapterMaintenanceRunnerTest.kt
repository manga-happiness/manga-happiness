package app.mangahappiness.server.scheduling

import app.mangahappiness.application.stores.ChapterMaintenanceStore
import app.mangahappiness.application.stores.DownloadedChapterStore
import app.mangahappiness.domain.models.download.DownloadedChapter
import app.mangahappiness.domain.models.download.OutputFormat
import app.mangahappiness.domain.models.image.ImageFormat
import app.mangahappiness.domain.models.maintenance.ChapterMaintenanceKind
import app.mangahappiness.domain.models.maintenance.ChapterMaintenanceOutcome
import app.mangahappiness.domain.models.maintenance.ChapterMaintenanceRun
import app.mangahappiness.domain.models.maintenance.ChapterMaintenanceState
import app.mangahappiness.domain.models.maintenance.ChapterMaintenanceTask
import app.mangahappiness.infrastructure.storage.LocalChapterOutputReader
import app.mangahappiness.server.testing.ReadingLibraryFixture
import app.mangahappiness.server.testing.TestImageEngines
import app.mangahappiness.server.testing.TestServer
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * The chapter maintenance worker of a running backend: its own thread, cancellation through the
 * engine, resumption after a restart and the cancellation a restore requests before it is applied,
 * whatever the kind of the active run.
 */
@Timeout(180)
class ChapterMaintenanceRunnerTest {
    @TempDir lateinit var directory: Path

    private val downloads: Path by lazy { Files.createDirectories(directory.resolve("downloads")).toRealPath() }

    private fun start(
        engine: TestImageEngines.HeaderOnly,
        enabled: Boolean = true,
    ): TestServer =
        TestServer.start(
            directory,
            downloads,
            mapOf("manga.chapter-maintenance-enabled" to enabled.toString()),
            TestImageEngines.using(engine),
        )

    /** [count] downloaded chapters (`job-001`…) of one PNG page each, as folders or CBZs. */
    private fun chapters(
        app: TestServer,
        count: Int,
        cbz: Boolean = false,
    ): List<String> {
        val fixture = ReadingLibraryFixture(app, downloads).also { it.install() }
        return (1..count).map { index ->
            val id = "job-%03d".format(index)
            fixture.complete(id, "chapter-$index", cbz = cbz, seed = index, imageCount = 1)
            id
        }
    }

    /** The downloaded chapter [id] as recorded now. */
    private fun TestServer.chapter(id: String): DownloadedChapter = checkNotNull(get(DownloadedChapterStore::class.java).downloaded(id))

    /** Whether downloaded chapter [id] is recorded in [format], its output is there in that container and served. */
    private fun TestServer.servedAs(
        id: String,
        format: OutputFormat,
    ): Boolean {
        val chapter = chapter(id)
        val output = downloads.resolve(chapter.relativePath)
        val container = if (format == OutputFormat.CBZ) Files.isRegularFile(output) else Files.isDirectory(output)
        return chapter.format == format && container && LocalChapterOutputReader(downloads).images(chapter)?.size == 1
    }

    /**
     * Holds the guard of downloaded chapter [id] until the maintenance worker is processing it, then
     * runs [whileBlocked] and releases the guard: the worker cannot swap that chapter in before
     * [whileBlocked] returns.
     */
    private fun TestServer.blockAt(
        id: String,
        whileBlocked: () -> Unit,
    ) {
        components.downloads.chapterGuard.locked(id) {
            eventually {
                components.chapterMaintenance.service
                    .progress()
                    ?.downloadId == id
            }
            whileBlocked()
        }
    }

    /**
     * Runs [stop] (which closes the maintenance worker) on another thread and returns it once the
     * worker was asked to stop and [stop] waits for it.
     */
    private fun stopping(stop: () -> Unit): Thread {
        val stopper = Thread(stop).also(Thread::start)
        eventually {
            stopper.stackTrace.any { it.className == ChapterMaintenanceRunner::class.java.name && it.methodName == "close" } ||
                !stopper.isAlive
        }
        return stopper
    }

    private fun TestServer.run(kind: ChapterMaintenanceKind = ChapterMaintenanceKind.IMAGE_FORMAT): ChapterMaintenanceRun? =
        get(ChapterMaintenanceStore::class.java).current(kind)

    private fun TestServer.outcomes(kind: ChapterMaintenanceKind = ChapterMaintenanceKind.IMAGE_FORMAT): List<ChapterMaintenanceOutcome> =
        get(ChapterMaintenanceStore::class.java).items(checkNotNull(run(kind)).id).map { it.outcome }

    /** The image names of downloaded chapter [id]'s folder. */
    private fun TestServer.images(id: String): List<String> {
        val output = downloads.resolve(checkNotNull(get(DownloadedChapterStore::class.java).downloaded(id)).relativePath)
        return Files.list(output).use { files ->
            files
                .map { it.fileName.toString() }
                .filter { it != "manifest.json" }
                .sorted()
                .toList()
        }
    }

    private fun eventually(condition: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(60)
        while (!condition()) {
            check(System.nanoTime() < deadline) { "condition not reached" }
            Thread.sleep(10)
        }
    }

    /** Waits, as libvips polls, until the conversion cancels the render in progress; false after five seconds. */
    private fun awaitCancellation(cancelled: () -> Boolean): Boolean {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        while (!cancelled()) {
            if (System.nanoTime() > deadline) return false
            Thread.sleep(5)
        }
        return true
    }

    @Test
    fun `Cancel in the middle - 40 stay converted, the 41st keeps its original and the run ends cancelled`() {
        val rendering = CountDownLatch(1)
        val interrupted = AtomicBoolean(false)
        val engine =
            TestImageEngines.HeaderOnly { call, cancelled ->
                if (call == 41) {
                    rendering.countDown()
                    interrupted.set(awaitCancellation(cancelled))
                }
            }
        start(engine).use { app ->
            val ids = chapters(app, 100)
            val original = app.images(ids[40])
            val administration = app.components.chapterMaintenance.administration
            administration.startImageFormat("JPEG", 80, emptyList(), null)
            assertTrue(rendering.await(60, TimeUnit.SECONDS))
            assertEquals(ChapterMaintenanceState.CANCELLING, administration.cancel()?.state)
            eventually { app.run()?.state == ChapterMaintenanceState.CANCELLED }

            assertTrue(interrupted.get(), "the engine call in progress was cancelled")
            val run = checkNotNull(app.run())
            // The interrupted 41st chapter stays pending, so the counts keep adding up to the total: 59 never
            // reached plus the 41st make 60 remaining (the scenario text counts only the 59 never reached).
            assertEquals(listOf(40, 0, 0, 60), listOf(run.converted, run.already, run.failed, run.remaining))
            assertEquals(List(40) { ChapterMaintenanceOutcome.CONVERTED } + List(60) { ChapterMaintenanceOutcome.PENDING }, app.outcomes())
            assertEquals(listOf("000000__000000.jpg"), app.images(ids[39]))
            assertEquals(original, app.images(ids[40]))
            assertEquals(listOf("000000__000000.png"), app.images(ids[99]))
            assertEquals(41, engine.renders, "nothing after the 41st chapter was touched")
            Thread.sleep(200)
            assertEquals(41, engine.renders)
        }
    }

    @Test
    fun `Restart during a run - the next start resumes the same remaining chapters with the same format and quality`() {
        val stopped = CountDownLatch(1)
        val first =
            TestImageEngines.HeaderOnly { call, cancelled ->
                if (call == 11) {
                    stopped.countDown()
                    awaitCancellation(cancelled)
                }
            }
        val runId =
            start(first).use { app ->
                chapters(app, 40)
                val run =
                    app.components.chapterMaintenance.administration
                        .startImageFormat("WEBP", 55, emptyList(), null)
                assertTrue(stopped.await(60, TimeUnit.SECONDS))
                run.id
            }
        // The stop interrupted the 11th chapter: it stays pending and the run stays running.
        val second = TestImageEngines.HeaderOnly()
        start(second).use { app ->
            eventually { app.run()?.state == ChapterMaintenanceState.COMPLETED }
            val run = checkNotNull(app.run())
            assertEquals(runId, run.id)
            val task = run.task as ChapterMaintenanceTask.ImageFormat
            assertEquals(ImageFormat.WEBP, task.format)
            assertEquals(55, task.quality)
            assertEquals(listOf(40, 0, 0, 0), listOf(run.converted, run.already, run.failed, run.remaining))
            assertEquals(30, second.renders, "only the 30 remaining chapters, the interrupted one included")
            assertEquals(listOf("000000__000000.webp"), app.images("job-011"))
        }
    }

    @Test
    fun `Restart while cancelling - the next start ends it cancelled without processing more chapters`() {
        val runId =
            start(TestImageEngines.HeaderOnly(), enabled = false).use { app ->
                chapters(app, 3)
                val administration = app.components.chapterMaintenance.administration
                val run = administration.startImageFormat("JPEG", 80, emptyList(), null)
                assertEquals(ChapterMaintenanceState.CANCELLING, administration.cancel()?.state)
                run.id
            }
        val engine = TestImageEngines.HeaderOnly()
        start(engine).use { app ->
            val run = checkNotNull(app.run())
            assertEquals(runId, run.id)
            assertEquals(ChapterMaintenanceState.CANCELLED, run.state)
            assertEquals(listOf(0, 3), listOf(run.converted, run.remaining))
            Thread.sleep(200)
            assertEquals(0, engine.renders)
            assertEquals(listOf("000000__000000.png"), app.images("job-001"))
        }
    }

    @Test
    fun `Restore during a conversion - the conversion is cancelled before the restore stops the process`() {
        val rendering = CountDownLatch(1)
        val interrupted = AtomicBoolean(false)
        val engine =
            TestImageEngines.HeaderOnly { call, cancelled ->
                if (call == 2) {
                    rendering.countDown()
                    interrupted.set(awaitCancellation(cancelled))
                }
            }
        start(engine).use { app ->
            val ids = chapters(app, 5)
            app.components.chapterMaintenance.administration
                .startImageFormat("JPEG", 80, emptyList(), null)
            assertTrue(rendering.await(60, TimeUnit.SECONDS))
            // What the restore runs before it takes the safety copy and applies the backup.
            app.components.restore.stopWork()
            assertTrue(interrupted.get())
            val run = checkNotNull(app.run())
            assertEquals(ChapterMaintenanceState.CANCELLED, run.state, "cancelled before the restore goes on")
            assertEquals(listOf(1, 4), listOf(run.converted, run.remaining))
            assertEquals(listOf("000000__000000.png"), app.images(ids[1]), "the chapter in progress keeps its original")
            // The worker stopped: nothing else is converted.
            Thread.sleep(200)
            assertEquals(2, engine.renders)
        }
    }

    @Test
    fun `Restart while cancelling a container conversion - the next start ends it cancelled, whatever its kind`() {
        val runId =
            start(TestImageEngines.HeaderOnly(), enabled = false).use { app ->
                chapters(app, 3)
                val administration = app.components.chapterMaintenance.administration
                val run = administration.startContainer("CBZ", emptyList(), null)
                assertEquals(ChapterMaintenanceState.CANCELLING, administration.cancel()?.state)
                run.id
            }
        start(TestImageEngines.HeaderOnly()).use { app ->
            val run = checkNotNull(app.run(ChapterMaintenanceKind.CONTAINER))
            assertEquals(runId, run.id)
            assertEquals(ChapterMaintenanceState.CANCELLED, run.state)
            assertEquals(listOf(0, 3), listOf(run.converted, run.remaining))
            assertEquals(null, app.run(ChapterMaintenanceKind.IMAGE_FORMAT))
            assertEquals(listOf("000000__000000.png"), app.images("job-001"))
        }
    }

    @Test
    fun `Restore during a container conversion - the run is cancelled before the restore goes on and blocks no image run`() {
        // Without a worker the container run stays running, as during a chapter, until the restore stops the work.
        start(TestImageEngines.HeaderOnly(), enabled = false).use { app ->
            chapters(app, 2)
            val administration = app.components.chapterMaintenance.administration
            val container = administration.startContainer("cbz", emptyList(), null)
            app.components.restore.stopWork()
            val run = checkNotNull(app.run(ChapterMaintenanceKind.CONTAINER))
            assertEquals(container.id, run.id)
            assertEquals(ChapterMaintenanceState.CANCELLED, run.state, "cancelled before the restore goes on")
            assertEquals(listOf(0, 2), listOf(run.converted, run.remaining))
            assertEquals(null, app.get(ChapterMaintenanceStore::class.java).active())
            // Nothing holds the single maintenance slot any more.
            assertEquals(ChapterMaintenanceState.RUNNING, administration.startImageFormat("JPEG", 80, emptyList(), null).state)
        }
    }

    @Test
    fun `Cancel in the middle of a container conversion - converted chapters stay CBZ, the one in progress stays a folder`() {
        start(TestImageEngines.HeaderOnly()).use { app ->
            val ids = chapters(app, 10)
            val original = app.images(ids[4])
            val administration = app.components.chapterMaintenance.administration
            administration.startContainer("CBZ", emptyList(), null)
            app.blockAt(ids[4]) { assertEquals(ChapterMaintenanceState.CANCELLING, administration.cancel()?.state) }
            eventually { app.run(ChapterMaintenanceKind.CONTAINER)?.state == ChapterMaintenanceState.CANCELLED }

            val run = checkNotNull(app.run(ChapterMaintenanceKind.CONTAINER))
            assertEquals(listOf(4, 0, 0, 6), listOf(run.converted, run.already, run.failed, run.remaining))
            assertEquals(
                List(4) { ChapterMaintenanceOutcome.CONVERTED } + List(6) { ChapterMaintenanceOutcome.PENDING },
                app.outcomes(ChapterMaintenanceKind.CONTAINER),
            )
            for (id in ids.take(4)) assertTrue(app.servedAs(id, OutputFormat.CBZ), id)
            for (id in ids.drop(4)) assertTrue(app.servedAs(id, OutputFormat.FOLDER), id)
            assertEquals(original, app.images(ids[4]), "the chapter in progress keeps its original")
            assertTrue(Files.notExists(downloads.resolve("${app.chapter(ids[4]).relativePath}.cbz")), "nothing left where the CBZ would go")
        }
    }

    @Test
    fun `Restart during a container run - the next start resumes the same remaining chapters with the same target`() {
        val first = start(TestImageEngines.HeaderOnly())
        val ids = chapters(first, 40, cbz = true)
        val started =
            first.components.chapterMaintenance.administration
                .startContainer("FOLDER", emptyList(), null)
        var closer: Thread? = null
        // The stop arrives while the 11th chapter is being converted: it stays pending and the run stays running.
        first.blockAt(ids[10]) { closer = stopping(first::close) }
        checkNotNull(closer).join(60_000)
        start(TestImageEngines.HeaderOnly()).use { app ->
            eventually { app.run(ChapterMaintenanceKind.CONTAINER)?.state == ChapterMaintenanceState.COMPLETED }
            val run = checkNotNull(app.run(ChapterMaintenanceKind.CONTAINER))
            assertEquals(started.id, run.id)
            assertEquals(ChapterMaintenanceTask.Container(OutputFormat.FOLDER), run.task)
            assertEquals(listOf(40, 0, 0, 0), listOf(run.converted, run.already, run.failed, run.remaining))
            for (id in ids) assertTrue(app.servedAs(id, OutputFormat.FOLDER), id)
            assertEquals(listOf("000000__000000.png"), app.images(ids[10]))
            val processing = downloads.resolve("staging/.processing")
            val leftovers = if (Files.isDirectory(processing)) Files.list(processing).use { it.toList() } else emptyList()
            assertTrue(leftovers.none { it.fileName.toString().startsWith("rewrite-") }, leftovers.toString())
        }
    }

    @Test
    fun `Restore during a running container conversion - the chapter in progress keeps its original and the run ends cancelled`() {
        start(TestImageEngines.HeaderOnly()).use { app ->
            val ids = chapters(app, 5)
            app.components.chapterMaintenance.administration
                .startContainer("CBZ", emptyList(), null)
            var stopper: Thread? = null
            // What the restore runs before it takes the safety copy and applies the backup.
            app.blockAt(ids[1]) { stopper = stopping { app.components.restore.stopWork() } }
            checkNotNull(stopper).join(60_000)
            val run = checkNotNull(app.run(ChapterMaintenanceKind.CONTAINER))
            assertEquals(ChapterMaintenanceState.CANCELLED, run.state, "cancelled before the restore goes on")
            assertEquals(listOf(1, 4), listOf(run.converted, run.remaining))
            assertTrue(app.servedAs(ids[0], OutputFormat.CBZ))
            for (id in ids.drop(1)) assertTrue(app.servedAs(id, OutputFormat.FOLDER), id)
        }
    }
}
