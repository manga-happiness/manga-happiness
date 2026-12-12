package app.mangahappiness.infrastructure.storage

import app.mangahappiness.application.ChapterMaintenanceFailure
import app.mangahappiness.application.models.ChapterMaintenanceProgress
import app.mangahappiness.application.models.ChapterOperationResult
import app.mangahappiness.application.ports.ChapterMaintenanceOperation
import app.mangahappiness.application.services.ChapterMaintenanceAdministration
import app.mangahappiness.application.services.ChapterMaintenanceService
import app.mangahappiness.application.stores.CategoryStore
import app.mangahappiness.application.stores.ChapterMaintenanceStore
import app.mangahappiness.domain.models.catalog.CatalogSnapshot
import app.mangahappiness.domain.models.catalog.Manga
import app.mangahappiness.domain.models.catalog.MangaDetails
import app.mangahappiness.domain.models.download.DownloadOrigin
import app.mangahappiness.domain.models.download.DownloadedChapter
import app.mangahappiness.domain.models.download.OutputFormat
import app.mangahappiness.domain.models.image.ImageEncoding
import app.mangahappiness.domain.models.image.ImageFormat
import app.mangahappiness.domain.models.maintenance.ChapterMaintenanceKind
import app.mangahappiness.domain.models.maintenance.ChapterMaintenanceRun
import app.mangahappiness.domain.models.maintenance.ChapterMaintenanceState
import app.mangahappiness.domain.models.maintenance.ChapterMaintenanceTask
import app.mangahappiness.domain.models.source.SourceReference
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path

/** Starting, cancelling and reading maintenance runs: the scope fixed at the start and the typed refusals. */
@WithPersistence
class ChapterMaintenanceAdministrationTest {
    @TempDir lateinit var directory: Path

    /** The administration never changes outputs; only the worker does. */
    private val unusedOperation =
        object : ChapterMaintenanceOperation {
            override val label = "Unused"

            override fun apply(
                run: ChapterMaintenanceRun,
                chapter: DownloadedChapter,
                progress: (done: Int, total: Int) -> Unit,
                cancelled: () -> Boolean,
            ): ChapterOperationResult = error("The administration never changes outputs")
        }

    private inner class Context {
        val database = PersistenceFixture(directory.resolve("administration.sqlite")).also { it.installFixtureSource("toon") }
        val repositories = BusinessRepositories(database)
        val library = libraryRepository(database)
        val categories = database.bean<CategoryStore>()
        val store = database.bean<ChapterMaintenanceStore>()
        val service =
            ChapterMaintenanceService(
                store,
                repositories,
                ChapterMaintenanceKind.entries.associateWith { unusedOperation },
                { false },
            )
        val administration = ChapterMaintenanceAdministration(store, service, { 100 })
        val collection = categories.create("Coleção")
        val other = categories.create("Outras")

        /** A server library work of `toon` with [categoryIds], and its downloaded chapter [id]. */
        fun work(
            mangaId: String,
            id: String,
            vararg categoryIds: String,
        ) {
            val entry =
                library.add(
                    CatalogSnapshot(MangaDetails(Manga(SourceReference("toon", mangaId, "{}"), "Work $mangaId"), emptyList(), "r"), 1),
                )
            categories.assign(entry.libraryId, categoryIds.toSet())
            downloaded(id, mangaId)
        }

        fun downloaded(
            id: String,
            mangaId: String,
            origin: DownloadOrigin = DownloadOrigin.DOWNLOADED,
        ) {
            repositories.register(
                DownloadedOutputs.chapter(
                    id,
                    "library/$mangaId/$id",
                    chapterId = "c-$id",
                    sourceId = "toon",
                    mangaId = mangaId,
                    origin = origin,
                ),
            )
        }

        init {
            work("in-collection", "a", collection.id)
            work("in-both", "b", collection.id, other.id)
            work("uncategorized", "c")
            work("other", "d", other.id)
            downloaded("outside", "not-in-library")
            downloaded("imported", "also-not-in-library", DownloadOrigin.IMPORTED)
        }

        fun current(kind: ChapterMaintenanceKind = ChapterMaintenanceKind.IMAGE_FORMAT): ChapterMaintenanceRun? =
            administration.overview().of(kind)?.run

        fun items(kind: ChapterMaintenanceKind = ChapterMaintenanceKind.IMAGE_FORMAT): List<String> =
            store.items(checkNotNull(current(kind)).id).map { it.downloadId }
    }

    @Test
    fun `All categories - every downloaded chapter enters, imported ones and those outside the library included`() {
        val context = Context()
        val run = context.administration.startImageFormat("webp", 80, emptyList(), "admin")
        val task = run.task as ChapterMaintenanceTask.ImageFormat
        assertEquals(ImageFormat.WEBP, task.format)
        assertEquals(80, task.quality)
        assertEquals(emptyList<String>(), run.categoryIds)
        assertEquals(6, run.total)
        assertEquals(listOf("a", "b", "c", "d", "outside", "imported"), context.items())
        assertEquals("admin", run.requestedBy)
        assertEquals(100L, run.startedAt)
    }

    @Test
    fun `Selected categories - only chapters of server works in a chosen category enter`() {
        val context = Context()
        val run = context.administration.startImageFormat("JPEG", 75, listOf(context.collection.id), null)
        assertEquals(listOf(context.collection.id), run.categoryIds)
        assertEquals(listOf("a", "b"), context.items())

        context.store.finish(run.id, ChapterMaintenanceState.CANCELLED, 200)
        val both = context.administration.startImageFormat("JPEG", 75, listOf(context.collection.id, context.other.id), null)
        assertEquals(listOf("a", "b", "d"), context.items(), "a chapter in two chosen categories enters once")
        assertEquals(listOf(context.collection.id, context.other.id).sorted(), both.categoryIds)
    }

    @Test
    fun `a container conversion takes the same scope, with its target case ignored`() {
        val context = Context()
        val all = context.administration.startContainer("cbz", emptyList(), "admin")
        assertEquals(ChapterMaintenanceTask.Container(OutputFormat.CBZ), all.task)
        assertEquals(listOf("a", "b", "c", "d", "outside", "imported"), context.items(ChapterMaintenanceKind.CONTAINER))
        context.store.finish(all.id, ChapterMaintenanceState.CANCELLED, 200)

        val selected = context.administration.startContainer(" Folder ", listOf(context.other.id), null)
        assertEquals(ChapterMaintenanceTask.Container(OutputFormat.FOLDER), selected.task)
        assertEquals(listOf("b", "d"), context.items(ChapterMaintenanceKind.CONTAINER))
        assertNull(context.current(ChapterMaintenanceKind.IMAGE_FORMAT))
    }

    @Test
    fun `Chapter downloaded during the run - it does not enter the run that already started`() {
        val context = Context()
        val run = context.administration.startImageFormat("JPEG", 80, emptyList(), null)
        context.downloaded("late", "not-in-library")
        assertEquals(6, context.current()?.total)
        assertEquals(run.total, context.items().size)
        assertEquals(false, "late" in context.items())
    }

    @Test
    fun `Second request while running - a conflict that leaves the running conversion as it is`() {
        val context = Context()
        val running = context.administration.startImageFormat("JPEG", 80, emptyList(), null)
        val refused = assertThrows<ChapterMaintenanceFailure> { context.administration.startImageFormat("WEBP", 80, emptyList(), null) }
        assertEquals(ChapterMaintenanceFailure.ALREADY_RUNNING, refused.code)
        assertEquals("CONVERSION_ALREADY_RUNNING", refused.code)
        assertEquals(running, context.current())

        // Cancelling is idempotent and the cancelling run still refuses a new one.
        assertEquals(ChapterMaintenanceState.CANCELLING, context.administration.cancel()?.state)
        val revision = context.administration.revision()
        assertEquals(ChapterMaintenanceState.CANCELLING, context.administration.cancel()?.state)
        assertEquals(revision, context.administration.revision())
        assertEquals(
            ChapterMaintenanceFailure.ALREADY_RUNNING,
            assertThrows<ChapterMaintenanceFailure> { context.administration.startImageFormat("WEBP", 80, emptyList(), null) }.code,
        )
        assertEquals(ImageFormat.JPEG, (context.current()?.task as ChapterMaintenanceTask.ImageFormat).format)
    }

    @Test
    fun `Request while a container conversion runs - a conflict between kinds, both ways, and cancel stops either kind`() {
        val context = Context()
        val container = context.administration.startContainer("CBZ", emptyList(), null)
        assertEquals(
            ChapterMaintenanceFailure.ALREADY_RUNNING,
            assertThrows<ChapterMaintenanceFailure> { context.administration.startImageFormat("JPEG", 80, emptyList(), null) }.code,
        )
        assertNull(context.current(ChapterMaintenanceKind.IMAGE_FORMAT))
        assertEquals(ChapterMaintenanceState.RUNNING, context.current(ChapterMaintenanceKind.CONTAINER)?.state)

        val cancelled = checkNotNull(context.administration.cancel())
        assertEquals(listOf(container.id, "CANCELLING"), listOf(cancelled.id, cancelled.state.name))
        context.service.settleCancelling()

        val image = context.administration.startImageFormat("JPEG", 80, emptyList(), null)
        assertEquals(
            ChapterMaintenanceFailure.ALREADY_RUNNING,
            assertThrows<ChapterMaintenanceFailure> { context.administration.startContainer("FOLDER", emptyList(), null) }.code,
        )
        // Each kind shows its own run: the cancelled container one is still there.
        val overview = context.administration.overview()
        assertEquals(image.id, overview.imageFormat?.run?.id)
        assertEquals(container.id, overview.container?.run?.id)
        assertEquals(ChapterMaintenanceState.CANCELLED, overview.container?.run?.state)
        assertEquals(image.id, context.administration.cancel()?.id)
    }

    @Test
    fun `Quality out of range - a validation error and no conversion starts`() {
        val context = Context()
        for (quality in listOf(0, 101, -5)) {
            val refused =
                assertThrows<ChapterMaintenanceFailure> { context.administration.startImageFormat("WEBP", quality, emptyList(), null) }
            assertEquals(ChapterMaintenanceFailure.INVALID_QUALITY, refused.code, "quality $quality")
        }
        for (format in listOf("avif", "gif", "", "jpg2")) {
            val refused = assertThrows<ChapterMaintenanceFailure> { context.administration.startImageFormat(format, 80, emptyList(), null) }
            assertEquals(ChapterMaintenanceFailure.INVALID_FORMAT, refused.code, "format '$format'")
        }
        // PNG has no quality; JPEG and WebP need one.
        val invalidQualities: List<Pair<String, Int?>> = listOf("PNG" to 80, "png" to 100, "JPEG" to null, "WEBP" to null)
        for ((format, quality) in invalidQualities) {
            val refused =
                assertThrows<ChapterMaintenanceFailure> { context.administration.startImageFormat(format, quality, emptyList(), null) }
            assertEquals(ChapterMaintenanceFailure.INVALID_QUALITY, refused.code, "$format $quality")
        }
        // Empty filter, or a filter naming an unknown or repeated format.
        val empty =
            assertThrows<ChapterMaintenanceFailure> {
                context.administration.startImageFormat("JPEG", 80, emptyList(), null, emptyList())
            }
        assertEquals(ChapterMaintenanceFailure.EMPTY_SOURCE_FORMATS, empty.code)
        assertEquals("EMPTY_IMAGE_SOURCE_FORMATS", empty.code)
        for (sources in listOf(listOf("BMP"), listOf("WEBP", "webp"), listOf(""))) {
            val refused =
                assertThrows<ChapterMaintenanceFailure> { context.administration.startImageFormat("PNG", null, emptyList(), null, sources) }
            assertEquals(ChapterMaintenanceFailure.INVALID_SOURCE_FORMATS, refused.code, "$sources")
        }
        val unknown =
            assertThrows<ChapterMaintenanceFailure> { context.administration.startImageFormat("WEBP", 80, listOf("missing"), null) }
        assertEquals(ChapterMaintenanceFailure.CATEGORY_NOT_FOUND, unknown.code)
        assertNull(context.current())
        assertEquals(0L, context.administration.revision())
        assertNull(context.administration.cancel())

        val run = context.administration.startImageFormat("WEBP", 1, emptyList(), null)
        assertEquals(1, (run.task as ChapterMaintenanceTask.ImageFormat).quality)
    }

    @Test
    fun `PNG selected - a run converts to PNG without a quality, from the formats of its filter`() {
        val context = Context()
        val run = context.administration.startImageFormat("png", null, emptyList(), "admin", listOf(" webp", "avif"))
        assertEquals(ChapterMaintenanceTask.ImageFormat(ImageEncoding.Png, setOf(ImageFormat.WEBP, ImageFormat.AVIF)), run.task)
        assertEquals(run, context.current())
    }

    @Test
    fun `Invalid container target or unknown category - a validation error and no conversion starts`() {
        val context = Context()
        for (target in listOf("ZIP", "", "cbr", "folders", "JPEG")) {
            val refused = assertThrows<ChapterMaintenanceFailure> { context.administration.startContainer(target, emptyList(), null) }
            assertEquals(ChapterMaintenanceFailure.INVALID_TARGET, refused.code, "target '$target'")
            assertEquals("INVALID_CONTAINER_TARGET", refused.code)
        }
        val unknown =
            assertThrows<ChapterMaintenanceFailure> {
                context.administration.startContainer("CBZ", listOf(context.collection.id, "missing"), null)
            }
        assertEquals(ChapterMaintenanceFailure.CATEGORY_NOT_FOUND, unknown.code)
        assertNull(context.current(ChapterMaintenanceKind.CONTAINER))
        assertNull(context.store.active())
        assertEquals(0L, context.administration.revision())
    }

    @Test
    fun `the overview shows each kind's run and the chapter in progress only for the run being processed`() {
        val context = Context()
        val empty = context.administration.overview()
        assertNull(empty.imageFormat)
        assertNull(empty.container)

        val seen = mutableListOf<ChapterMaintenanceProgress?>()
        lateinit var administration: ChapterMaintenanceAdministration
        val observing =
            object : ChapterMaintenanceOperation {
                override val label = "Observing"

                override fun apply(
                    run: ChapterMaintenanceRun,
                    chapter: DownloadedChapter,
                    progress: (done: Int, total: Int) -> Unit,
                    cancelled: () -> Boolean,
                ): ChapterOperationResult {
                    progress(1, 2)
                    val overview = administration.overview()
                    seen += overview.container?.progress
                    assertNull(overview.imageFormat?.progress)
                    return ChapterOperationResult.Unchanged
                }
            }
        val service =
            ChapterMaintenanceService(context.store, context.repositories, mapOf(ChapterMaintenanceKind.CONTAINER to observing), { false })
        administration = ChapterMaintenanceAdministration(context.store, service, { 100 })
        administration.startImageFormat("JPEG", 80, listOf(context.other.id), null)
        context.store.finish(checkNotNull(context.store.active()).id, ChapterMaintenanceState.COMPLETED, 150)
        val run = administration.startContainer("CBZ", listOf(context.collection.id), null)
        service.runActive { false }

        assertEquals(listOf("a", "b"), seen.map { checkNotNull(it).downloadId })
        assertTrue(seen.all { it?.runId == run.id && it.filesDone == 1 && it.filesTotal == 2 }, seen.toString())
        val overview = administration.overview()
        assertEquals(ChapterMaintenanceState.COMPLETED, overview.container?.run?.state)
        assertEquals(2, overview.container?.run?.already)
        assertNull(overview.container?.progress)
        assertEquals(ChapterMaintenanceState.COMPLETED, overview.imageFormat?.run?.state)
        assertEquals(context.store.revision() + service.progressChanges(), administration.revision())
    }
}
