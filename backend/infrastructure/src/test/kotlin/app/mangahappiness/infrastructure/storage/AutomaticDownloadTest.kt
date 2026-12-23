package app.mangahappiness.infrastructure.storage

import app.mangahappiness.application.SourceRuntime
import app.mangahappiness.application.models.RuntimeState
import app.mangahappiness.application.services.AutomaticDownloadService
import app.mangahappiness.application.services.DownloadService
import app.mangahappiness.application.services.SourceService
import app.mangahappiness.application.stores.CategoryStore
import app.mangahappiness.application.stores.LibraryAutomationStore
import app.mangahappiness.domain.models.catalog.CatalogSnapshot
import app.mangahappiness.domain.models.catalog.Chapter
import app.mangahappiness.domain.models.catalog.Manga
import app.mangahappiness.domain.models.catalog.MangaDetails
import app.mangahappiness.domain.models.download.JobOrigin
import app.mangahappiness.domain.models.download.JobStatus
import app.mangahappiness.domain.models.library.AutomaticDownloadSettings
import app.mangahappiness.domain.models.library.CategoryRule
import app.mangahappiness.domain.models.library.CategoryUse
import app.mangahappiness.domain.models.library.DiscoveryOrigin
import app.mangahappiness.domain.models.source.SourceDescriptor
import app.mangahappiness.domain.models.source.SourceReference
import app.mangahappiness.infrastructure.storage.exposed.tables.ChapterDiscoveriesTable
import app.mangahappiness.infrastructure.storage.exposed.tables.ChapterDiscoveryItemsTable
import org.jetbrains.exposed.v1.core.SortOrder
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.lang.reflect.Proxy
import java.nio.file.Path
import java.util.UUID

@WithPersistence
class AutomaticDownloadTest {
    @TempDir lateinit var directory: Path
    private var time = 1_000L
    private val manga = Manga(SourceReference("toon", "42", """{"id":"42"}"""), "Obra")
    private var listed = listOf(chapter("c2", "2"), chapter("c1", "1"))

    private fun chapter(
        id: String,
        number: String?,
    ) = Chapter(SourceReference("toon", id, """{"id":"$id"}"""), manga.reference.id, "Capítulo ${number ?: id}", number)

    private val runtime =
        Proxy.newProxyInstance(SourceRuntime::class.java.classLoader, arrayOf(SourceRuntime::class.java)) { _, method, _ ->
            when (method.name) {
                "sources" -> listOf(SourceDescriptor("toon", "Toon", "pt-br", "1.0.0", emptyMap(), "fixture-a"))
                "state" -> RuntimeState(emptyList(), emptyList())
                "savePreferences" -> emptyMap<String, Any?>()
                "details", "updateDetails" -> MangaDetails(manga, listed, "fixture-a")
                else -> error("unexpected runtime call ${method.name}")
            }
        } as SourceRuntime

    private data class DiscoveryRow(
        val discoveryId: String,
        val automationState: String,
    )

    private inner class Context {
        val database = PersistenceFixture(directory.resolve("auto-${UUID.randomUUID()}.sqlite")).also { it.installFixtureSource("toon") }
        val repositories = BusinessRepositories(database)
        val library = libraryRepository(database)
        val sources =
            SourceService(
                runtime,
                repositories,
                MemoryTransientCatalog({ time }),
                repositories,
                { time },
                library,
                repositories,
                installations = SourceRepositories(database),
            )
        val downloads = DownloadService(repositories, repositories, sources, { time })
        val store = database.bean<LibraryAutomationStore>()
        val categories = database.bean<CategoryStore>()
        val automatic = AutomaticDownloadService(store, sources, downloads, repositories, repositories, categories)
        val discoveries = Discoveries()
        val libraryId = library.add(CatalogSnapshot(MangaDetails(manga, listed, "fixture-a"), time)).libraryId

        fun discover(vararg chapters: Chapter) {
            listed = chapters.toList() + listed
            sources.checkLibraryEntry(libraryId, DiscoveryOrigin.SCHEDULED, "run-1")?.let { automatic.admit(listOf(it)) }
        }

        fun outcomes() =
            database.persistence.db.read {
                ChapterDiscoveryItemsTable
                    .selectAll()
                    .orderBy(ChapterDiscoveryItemsTable.id to SortOrder.ASC)
                    .associate { it[ChapterDiscoveryItemsTable.chapterId] to it[ChapterDiscoveryItemsTable.outcome] }
            }

        /** Reads the `chapter_discoveries` rows of this database. */
        inner class Discoveries {
            fun findAll(): List<DiscoveryRow> =
                database.persistence.db.read {
                    ChapterDiscoveriesTable.selectAll().orderBy(ChapterDiscoveriesTable.id to SortOrder.ASC).map {
                        DiscoveryRow(it[ChapterDiscoveriesTable.discoveryId], it[ChapterDiscoveriesTable.automationState])
                    }
                }
        }

        fun automaticJobs() = repositories.jobs().filter { it.origin == JobOrigin.AUTOMATIC }
    }

    @Test
    fun `defaults are on and a discovered chapter is admitted with automatic origin`() {
        val context = Context()
        assertEquals(AutomaticDownloadSettings(downloadNew = true, skipDuplicates = true), context.automatic.settings())
        assertTrue(context.repositories.jobs().isEmpty())
        context.discover(chapter("c3", "3"))

        val job = context.automaticJobs().single()
        assertEquals("c3", job.chapterId)
        assertEquals("3", job.chapterNumber)
        assertEquals(context.libraryId, job.libraryId)
        assertEquals(
            context.discoveries
                .findAll()
                .single()
                .discoveryId,
            job.discoveryId,
        )
        assertEquals(mapOf("c3" to "ADMITTED"), context.outcomes())
        assertEquals(
            "DONE",
            context.discoveries
                .findAll()
                .single()
                .automationState,
        )
    }

    @Test
    fun `turned off, the discovery is recorded without downloads`() {
        val context = Context()
        context.automatic.saveSettings(AutomaticDownloadSettings(downloadNew = false, skipDuplicates = true))
        context.discover(chapter("c3", "3"))
        assertTrue(context.repositories.jobs().isEmpty())
        assertEquals(mapOf("c3" to "SKIPPED_DISABLED"), context.outcomes())
    }

    @Test
    fun `an excluded category admits nothing`() {
        val context = Context()
        val paused = context.categories.create("Pausado")
        context.categories.assign(context.libraryId, setOf(paused.id))
        context.categories.saveRule(CategoryUse.DOWNLOAD.key, CategoryRule(exclude = setOf(paused.id)))
        context.discover(chapter("c3", "3"))
        assertTrue(context.repositories.jobs().isEmpty())
        assertEquals(mapOf("c3" to "SKIPPED_CATEGORY"), context.outcomes())
    }

    @Test
    fun `a chapter whose number is already downloaded is skipped unless the option is off`() {
        val context = Context()
        val existing = context.downloads.submitLibrary(context.libraryId, 1, listOf("c2")).single()
        context.repositories.updateJob(existing.copy(status = JobStatus.COMPLETED, revision = existing.revision))
        context.repositories.downloadedBy(context.repositories.job(existing.id)!!)
        context.discover(chapter("c2b", "2,0"), chapter("c3", "3"))
        assertEquals(mapOf("c2b" to "SKIPPED_DUPLICATE", "c3" to "ADMITTED"), context.outcomes())

        listed = listOf(chapter("c2", "2"), chapter("c1", "1"))
        val second = Context()
        second.automatic.saveSettings(AutomaticDownloadSettings(downloadNew = true, skipDuplicates = false))
        val again = second.downloads.submitLibrary(second.libraryId, 1, listOf("c2")).single()
        second.repositories.updateJob(again.copy(status = JobStatus.COMPLETED, revision = again.revision))
        second.repositories.downloadedBy(second.repositories.job(again.id)!!)
        second.discover(chapter("c2b", "2"))
        assertEquals(mapOf("c2b" to "ADMITTED"), second.outcomes())
        // Once downloaded, it takes the place of the earlier one.
        val replacing = second.automaticJobs().single()
        second.repositories.downloadedBy(replacing, createdAt = Long.MAX_VALUE)
        assertEquals(listOf(replacing.id), second.repositories.all().map { it.id })
    }

    @Test
    fun `reposts and baselines are never admitted and a handled discovery is not handled twice`() {
        val context = Context()
        listed = listOf(chapter("c2b", "2"), chapter("c1", "1"))
        context.sources.checkLibraryEntry(context.libraryId, DiscoveryOrigin.SCHEDULED, null)
        context.automatic.tick(null)
        assertTrue(context.repositories.jobs().isEmpty())

        context.discover(chapter("c3", "3"))
        context.automatic.tick(null)
        context.automatic.admit(context.store.pendingDiscoveries())
        assertEquals(1, context.automaticJobs().size)
    }

    @Test
    fun `discoveries outside a running check are handled by the tick`() {
        val context = Context()
        listed = listOf(chapter("c3", "3")) + listed
        context.sources.checkLibraryEntry(context.libraryId, DiscoveryOrigin.MANUAL, null)
        context.automatic.tick("other-run")
        assertEquals(listOf("c3"), context.automaticJobs().map { it.chapterId })

        listed = listOf(chapter("c4", "4")) + listed
        context.sources.checkLibraryEntry(context.libraryId, DiscoveryOrigin.SCHEDULED, "run-9")
        context.automatic.tick("run-9")
        assertEquals(1, context.automaticJobs().size)
        context.automatic.tick(null)
        assertEquals(2, context.automaticJobs().size)
    }
}
