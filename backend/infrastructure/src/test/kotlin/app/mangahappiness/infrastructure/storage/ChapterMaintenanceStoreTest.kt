package app.mangahappiness.infrastructure.storage

import app.mangahappiness.application.models.ChapterMaintenanceStartResult
import app.mangahappiness.application.stores.ChapterMaintenanceStore
import app.mangahappiness.domain.models.download.OutputFormat
import app.mangahappiness.domain.models.image.ImageConversionTarget
import app.mangahappiness.domain.models.image.ImageEncoding
import app.mangahappiness.domain.models.image.ImageFormat
import app.mangahappiness.domain.models.maintenance.ChapterMaintenanceKind
import app.mangahappiness.domain.models.maintenance.ChapterMaintenanceOutcome
import app.mangahappiness.domain.models.maintenance.ChapterMaintenanceRun
import app.mangahappiness.domain.models.maintenance.ChapterMaintenanceState
import app.mangahappiness.domain.models.maintenance.ChapterMaintenanceTask
import app.mangahappiness.infrastructure.storage.exposed.tables.ChapterMaintenanceRunsTable
import org.jetbrains.exposed.v1.jdbc.insert
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path

/** The durable maintenance runs over the migrated schema (opening the fixture also checks the mapping). */
@WithPersistence
class ChapterMaintenanceStoreTest {
    @TempDir lateinit var directory: Path

    private val images = ChapterMaintenanceKind.IMAGE_FORMAT
    private val containers = ChapterMaintenanceKind.CONTAINER

    private inner class Context {
        val database = PersistenceFixture(directory.resolve("maintenance.sqlite"))
        val repositories = BusinessRepositories(database)
        val store = database.bean<ChapterMaintenanceStore>()

        init {
            (1..3).forEach { repositories.register(DownloadedOutputs.chapter("d$it", "library/w/c$it", chapterId = "c$it")) }
        }

        fun start(
            id: String,
            task: ChapterMaintenanceTask = ChapterMaintenanceTask.ImageFormat(ImageEncoding.Jpeg(80)),
        ): ChapterMaintenanceStartResult = store.start(id, task, emptySet(), "admin", 10)

        fun started(
            id: String,
            task: ChapterMaintenanceTask = ChapterMaintenanceTask.ImageFormat(ImageEncoding.Jpeg(80)),
        ): ChapterMaintenanceRun = (start(id, task) as ChapterMaintenanceStartResult.Started).run

        fun container(
            id: String,
            target: OutputFormat = OutputFormat.CBZ,
        ): ChapterMaintenanceRun = started(id, ChapterMaintenanceTask.Container(target))

        /** Ends the active run [id] as completed. */
        fun complete(id: String): ChapterMaintenanceRun = checkNotNull(store.finish(id, ChapterMaintenanceState.COMPLETED, 40))
    }

    @Test
    fun `a run fixes its chapters in order and only one run is active, cancelling included`() {
        val context = Context()
        val run = context.started("run-1")
        val task = run.task as ChapterMaintenanceTask.ImageFormat
        assertEquals(ImageFormat.JPEG, task.format)
        assertEquals(80, task.quality)
        assertEquals(ChapterMaintenanceState.RUNNING, run.state)
        assertEquals(3, run.total)
        assertEquals(3, run.remaining)
        assertEquals(listOf("d1", "d2", "d3"), context.store.items("run-1").map { it.downloadId })
        assertEquals(listOf(0, 1, 2), context.store.items("run-1").map { it.position })

        val busy = context.start("run-2", ChapterMaintenanceTask.ImageFormat(ImageEncoding.Webp(50)))
        assertEquals("run-1", (busy as ChapterMaintenanceStartResult.Busy).run.id)
        assertEquals(ChapterMaintenanceState.CANCELLING, context.store.requestCancel()?.state)
        assertTrue(context.start("run-2") is ChapterMaintenanceStartResult.Busy, "a cancelling run still holds the slot")
        assertTrue(context.store.items("run-2").isEmpty())

        // The partial unique index refuses a second active row, of any kind, even past the store.
        assertThrows<Exception> {
            context.database.write {
                ChapterMaintenanceRunsTable.insert {
                    it[runId] = "forced"
                    it[kind] = ChapterMaintenanceKind.CONTAINER.name
                    it[imageFormat] = null
                    it[imageQuality] = null
                    it[containerFormat] = "CBZ"
                    it[state] = ChapterMaintenanceState.RUNNING.name
                    it[total] = 0
                    it[converted] = 0
                    it[already] = 0
                    it[failed] = 0
                    it[revision] = 99
                    it[startedAt] = 1
                    it[finishedAt] = null
                    it[requestedBy] = null
                }
            }
        }

        val cancelled = checkNotNull(context.store.finish("run-1", ChapterMaintenanceState.CANCELLED, 20))
        assertEquals(ChapterMaintenanceState.CANCELLED, cancelled.state)
        assertEquals(20L, cancelled.finishedAt)
        assertNull(context.store.finish("run-1", ChapterMaintenanceState.COMPLETED, 30), "a final state never changes")
        assertNull(context.store.nextPending("run-1"), "a finished run has nothing to process")

        // A new run replaces the finished one of its kind, with a greater revision.
        val second = context.started("run-2")
        assertTrue(second.revision > cancelled.revision)
        assertEquals("run-2", context.store.current(images)?.id)
        assertTrue(context.store.items("run-1").isEmpty(), "only the latest run of a kind is kept")
        assertEquals(second.revision, context.store.revision())
    }

    @Test
    fun `the parameters stored for a run are those of its kind`() {
        val context = Context()
        val run = context.container("folders", OutputFormat.FOLDER)
        assertEquals(ChapterMaintenanceKind.CONTAINER, run.kind)
        assertEquals(ChapterMaintenanceTask.Container(OutputFormat.FOLDER), context.store.current(containers)?.task)
        assertEquals(3, run.total)

        // A row whose parameters do not match its kind is refused by the schema.
        assertThrows<Exception> {
            context.database.write {
                ChapterMaintenanceRunsTable.insert {
                    it[runId] = "mixed"
                    it[kind] = ChapterMaintenanceKind.IMAGE_FORMAT.name
                    it[imageFormat] = "JPEG"
                    it[imageQuality] = 80
                    it[containerFormat] = "CBZ"
                    it[state] = ChapterMaintenanceState.COMPLETED.name
                    it[total] = 0
                    it[converted] = 0
                    it[already] = 0
                    it[failed] = 0
                    it[revision] = 99
                    it[startedAt] = 1
                    it[finishedAt] = 2
                    it[requestedBy] = null
                }
            }
        }
    }

    @Test
    fun `an item finishes only once, from pending and while its run is active, counting it with the revision`() {
        val context = Context()
        val run = context.started("run-1")
        assertEquals("d1", context.store.nextPending("run-1")?.downloadId)

        val counted = checkNotNull(context.store.finishItem("run-1", "d1", ChapterMaintenanceOutcome.CONVERTED, null))
        assertEquals(1, counted.converted)
        assertEquals(2, counted.remaining)
        assertTrue(counted.revision > run.revision)
        assertNull(context.store.finishItem("run-1", "d1", ChapterMaintenanceOutcome.FAILED, "LATE"), "an item ends once")
        assertEquals(1, context.store.current(images)?.converted)
        assertEquals(0, context.store.current(images)?.failed)

        checkNotNull(context.store.finishItem("run-1", "d2", ChapterMaintenanceOutcome.FAILED, "IMAGE_ENGINE_FAILED"))
        assertEquals("d3", context.store.nextPending("run-1")?.downloadId)
        val cancelling = checkNotNull(context.store.requestCancel())
        // A chapter that finished while the cancellation was requested still counts.
        val last = checkNotNull(context.store.finishItem("run-1", "d3", ChapterMaintenanceOutcome.ALREADY, null))
        assertEquals(ChapterMaintenanceState.CANCELLING, last.state)
        assertTrue(last.revision > cancelling.revision)
        assertEquals(listOf(1, 1, 1, 0), listOf(last.converted, last.already, last.failed, last.remaining))
        assertEquals("IMAGE_ENGINE_FAILED", context.store.items("run-1")[1].code)

        context.store.finish("run-1", ChapterMaintenanceState.CANCELLED, 50)
        val other = context.started("run-2")
        assertNull(
            context.store.finishItem("run-1", "d1", ChapterMaintenanceOutcome.CONVERTED, null),
            "a run that is not active counts nothing",
        )
        assertEquals(0, context.store.current(images)?.converted)
        assertEquals(other.id, context.store.current(images)?.id)
    }

    @Test
    fun `Filter survives a restart - a PNG run keeps its filter and resumes with it`() {
        val context = Context()
        val onlyWebp = setOf(ImageFormat.WEBP)
        val run = context.started("png", ChapterMaintenanceTask.ImageFormat(ImageEncoding.Png, onlyWebp))
        assertEquals(ChapterMaintenanceTask.ImageFormat(ImageEncoding.Png, onlyWebp), run.task)
        assertNull((run.task as ChapterMaintenanceTask.ImageFormat).quality)
        context.store.finishItem("png", "d1", ChapterMaintenanceOutcome.ALREADY, null)

        // The server restarts: the run is read again from the database.
        val reopened = PersistenceFixture(directory.resolve("maintenance.sqlite")).bean<ChapterMaintenanceStore>()
        val resumed = checkNotNull(reopened.active())
        assertEquals(ChapterMaintenanceTask.ImageFormat(ImageEncoding.Png, onlyWebp), resumed.task)
        assertEquals(ImageConversionTarget(ImageEncoding.Png, onlyWebp), (resumed.task as ChapterMaintenanceTask.ImageFormat).target)
        assertEquals("d2", reopened.nextPending("png")?.downloadId)
        reopened.finish("png", ChapterMaintenanceState.COMPLETED, 50)

        // A JPEG run with a filter of several formats, and one without a filter, read back the same way.
        val jpeg = ChapterMaintenanceTask.ImageFormat(ImageEncoding.Jpeg(90), setOf(ImageFormat.AVIF, ImageFormat.GIF))
        context.started("jpeg", jpeg)
        assertEquals(jpeg, PersistenceFixture(directory.resolve("maintenance.sqlite")).bean<ChapterMaintenanceStore>().active()?.task)
        context.complete("jpeg")
        context.started("all")
        assertEquals(
            ImageConversionTarget.ALL_SOURCE_FORMATS,
            (checkNotNull(context.store.active()).task as ChapterMaintenanceTask.ImageFormat).sources,
        )
    }

    @Test
    fun `without runs there is nothing current and cancelling changes nothing`() {
        val context = Context()
        assertNull(context.store.current(images))
        assertNull(context.store.current(containers))
        assertNull(context.store.active())
        assertEquals(0L, context.store.revision())
        assertNull(context.store.requestCancel())
        val run = context.started("run-1")
        context.complete(run.id)
        val revision = context.store.revision()
        assertNull(context.store.requestCancel(), "nothing is active: a finished run stays as it is")
        assertEquals(ChapterMaintenanceState.COMPLETED, context.store.current(images)?.state)
        assertEquals(revision, context.store.revision())
    }

    @Test
    fun `Request while a container conversion runs - an image conversion is refused, and the other way round`() {
        val context = Context()
        val container = context.container("container-1")
        val refused = context.start("images-1")
        assertEquals(container.id, (refused as ChapterMaintenanceStartResult.Busy).run.id)
        assertNull(context.store.current(images), "the refused start recorded nothing")
        assertTrue(context.store.items("images-1").isEmpty())
        assertEquals(container.id, context.store.active()?.id)

        // A cancelling container conversion still holds the slot.
        assertEquals(ChapterMaintenanceState.CANCELLING, context.store.requestCancel()?.state)
        assertTrue(context.start("images-1") is ChapterMaintenanceStartResult.Busy)
        context.store.finish(container.id, ChapterMaintenanceState.CANCELLED, 20)

        val image = context.started("images-1")
        val busy = context.start("container-2", ChapterMaintenanceTask.Container(OutputFormat.FOLDER))
        assertEquals(image.id, (busy as ChapterMaintenanceStartResult.Busy).run.id)
        assertEquals(container.id, context.store.current(containers)?.id, "the refused start left the last container run as it was")
        assertEquals(ChapterMaintenanceState.CANCELLED, context.store.current(containers)?.state)
        assertTrue(context.store.items("container-2").isEmpty())
    }

    @Test
    fun `Last run kept per maintenance - starting one kind deletes only the finished runs of that kind`() {
        val context = Context()
        val firstImages = context.complete(context.started("images-1").id)
        val firstContainers = context.complete(context.container("container-1").id)
        assertEquals(firstImages, context.store.current(images))
        assertEquals(firstContainers, context.store.current(containers))

        // A new container run keeps the last image run (and its items) and replaces the last container run.
        val running = context.container("container-2", OutputFormat.FOLDER)
        assertEquals(firstImages, context.store.current(images))
        assertEquals(3, context.store.items(firstImages.id).size)
        assertEquals(running.id, context.store.current(containers)?.id, "the active run of a kind comes first")
        assertTrue(context.store.items(firstContainers.id).isEmpty())
        assertNull(context.store.nextPending(firstImages.id), "only the active run has work")

        context.complete(running.id)
        val secondImages = context.started("images-2")
        assertEquals(secondImages.id, context.store.current(images)?.id)
        assertEquals(running.id, context.store.current(containers)?.id)
        assertTrue(context.store.items(firstImages.id).isEmpty())
    }

    @Test
    fun `the revision grows across kinds and never goes back`() {
        val context = Context()
        val revisions = mutableListOf<Long>()
        val image = context.started("images-1")
        revisions += image.revision
        revisions += checkNotNull(context.store.finishItem(image.id, "d1", ChapterMaintenanceOutcome.CONVERTED, null)).revision
        revisions += context.complete(image.id).revision
        val container = context.container("container-1")
        revisions += container.revision
        revisions += checkNotNull(context.store.finishItem(container.id, "d1", ChapterMaintenanceOutcome.ALREADY, null)).revision
        revisions += checkNotNull(context.store.requestCancel()).revision
        revisions += checkNotNull(context.store.finish(container.id, ChapterMaintenanceState.CANCELLED, 50)).revision
        // A new image run deletes the older image run, which held lower revisions: the global one stays the greatest.
        revisions += context.started("images-2").revision
        assertEquals(revisions.sorted().distinct(), revisions, "every change raises the revision: $revisions")
        assertEquals(revisions.last(), context.store.revision())
    }
}
