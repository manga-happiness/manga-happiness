package app.mangahappiness.infrastructure.storage

import app.mangahappiness.application.QueueFailure
import app.mangahappiness.application.SourceFailure
import app.mangahappiness.application.SourceRuntime
import app.mangahappiness.application.models.RuntimeState
import app.mangahappiness.application.models.SourceImage
import app.mangahappiness.application.models.SourceWork
import app.mangahappiness.application.models.SourceWorkState
import app.mangahappiness.application.services.DownloadService
import app.mangahappiness.application.services.LibraryCoverService
import app.mangahappiness.application.services.ManagementService
import app.mangahappiness.application.services.SourceService
import app.mangahappiness.application.stores.ChapterCheckStore
import app.mangahappiness.application.stores.LibraryCoverStore
import app.mangahappiness.application.stores.SourceInstallationStore
import app.mangahappiness.domain.models.catalog.CatalogCacheSettings
import app.mangahappiness.domain.models.catalog.CatalogPart
import app.mangahappiness.domain.models.catalog.CatalogSnapshot
import app.mangahappiness.domain.models.catalog.Chapter
import app.mangahappiness.domain.models.catalog.Manga
import app.mangahappiness.domain.models.catalog.MangaDetails
import app.mangahappiness.domain.models.catalog.MangaPage
import app.mangahappiness.domain.models.download.DownloadPage
import app.mangahappiness.domain.models.download.JobStatus
import app.mangahappiness.domain.models.download.PageStatus
import app.mangahappiness.domain.models.source.SourceDescriptor
import app.mangahappiness.domain.models.source.SourceReference
import app.mangahappiness.domain.models.source.session.SourceSession
import app.mangahappiness.infrastructure.storage.exposed.tables.ChaptersTable
import app.mangahappiness.infrastructure.storage.exposed.tables.MangasTable
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.ByteArrayInputStream
import java.lang.reflect.Proxy
import java.nio.file.Files
import java.nio.file.Path
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset

@WithPersistence
class CatalogLifecycleTest {
    @TempDir lateinit var directory: Path
    private var time = 0L
    private var searches = 0
    private var details = 0
    private val partials = mutableListOf<Pair<Boolean, Boolean>>()
    private val operationIds = mutableListOf<String?>()
    private val cancelled = mutableListOf<String>()
    private var cancelFails = false
    private var currentCover: String? = null
    private var coverBytes = byteArrayOf(1)
    private var coverFails = false
    private var coverCalls = 0
    private var runnerDown = false
    private var runnerSourceCalls = 0

    /** The session the runner opens on the source's first operation; only `state` announces it. */
    private var opens: SourceSession? = null
    private var liveSessions = emptyList<SourceSession>()
    private val manga = Manga(SourceReference("source", "9007199254740993", """{"id":"9007199254740993"}"""), "Title")
    private val chapter = Chapter(SourceReference("source", "chapter", """{"id":"chapter"}"""), manga.reference.id, "Chapter")
    private val runtime =
        Proxy.newProxyInstance(SourceRuntime::class.java.classLoader, arrayOf(SourceRuntime::class.java)) { _, method, args ->
            when (method.name) {
                "sources" -> {
                    runnerSourceCalls++
                    if (runnerDown) throw SourceFailure("RUNTIME_UNAVAILABLE", true)
                    listOf(SourceDescriptor("source", "Source", "en-us", "1.0.0", emptyMap(), "fixture-a"))
                }

                "filters" -> {
                    emptyList<Any>()
                }

                "savePreferences" -> {
                    args!![1]
                }

                "search" -> {
                    searches++
                    operationIds += args!!.getOrNull(4) as String?
                    opens?.let { liveSessions = listOf(it) }
                    MangaPage(listOf(manga), 1, false)
                }

                "state" -> {
                    RuntimeState(liveSessions, emptyList())
                }

                "work" -> {
                    val id = args!![0] as String
                    SourceWork(id, if (id == "request-verifying") SourceWorkState.WAITING else SourceWorkState.RUNNING, "", 0)
                }

                "cancel" -> {
                    cancelled += args!![0] as String
                    if (cancelFails) throw SourceFailure("OPERATION_NOT_FOUND")
                    Unit
                }

                "updateDetails" -> {
                    partials += (args!![1] as Boolean) to (args[2] as Boolean)
                    MangaDetails(
                        manga.copy(title = "Updated"),
                        listOf(chapter.copy(reference = SourceReference("source", "new", """{"id":"new"}"""))),
                        "fixture-a",
                    )
                }

                "details" -> {
                    details++
                    opens?.let { liveSessions = listOf(it) }
                    MangaDetails(manga.copy(coverUrl = currentCover), listOf(chapter), "fixture-a")
                }

                "cover" -> {
                    coverCalls++
                    if (coverFails) throw SourceFailure("INTERVENTION_REQUIRED")
                    SourceImage("image/png", coverBytes.size.toLong(), ByteArrayInputStream(coverBytes))
                }

                else -> {
                    error("Unexpected runtime call: ${method.name}")
                }
            }
        } as SourceRuntime

    @Test
    fun `installed sources are listed from the database without asking the runner`() {
        val repository = BusinessRepositories(PersistenceFixture(directory.resolve("listed.sqlite")))
        val sources = sources(repository)
        runnerDown = true
        val listed = sources.sources().single()
        assertEquals("source", listed.id)
        assertEquals("fixture-a", listed.sourceRevision)
        assertEquals(0, runnerSourceCalls)
        val failure = assertThrows(SourceFailure::class.java) { sources.search("source", 1, "query", emptyMap()) }
        assertEquals("RUNTIME_UNAVAILABLE", failure.code)
    }

    @Test
    fun `partial refresh requests only its part preserves the other and does not renew its ttl`() {
        val repository = BusinessRepositories(PersistenceFixture(directory.resolve("partial.sqlite")).also { it.installFixtureSource() })
        val sources = sources(repository)
        sources.saveCatalogCacheSettings(CatalogCacheSettings(30, 1))
        sources.search("source", 1, "query", emptyMap())
        val original = sources.details("source", manga.reference.id)
        assertEquals(0L, original.chaptersObtainedAt)
        time = 10_000
        val metadata = sources.details("source", manga.reference.id, true, CatalogPart.DETAILS)
        assertEquals("Updated", metadata.details.manga.title)
        assertEquals(original.details.chapters, metadata.details.chapters)
        assertEquals(original.chaptersObtainedAt, metadata.chaptersObtainedAt)
        assertEquals(listOf(true to false), partials)
        time = 20_000
        val chapters = sources.details("source", manga.reference.id, true, CatalogPart.CHAPTERS)
        assertEquals(metadata.details.manga, chapters.details.manga)
        assertEquals(listOf("new"), chapters.details.chapters.map { it.reference.id })
        assertEquals(20_000L, chapters.chaptersObtainedAt)
        assertEquals(listOf(true to false, false to true), partials)
        assertEquals(1, details)
        time = 60_000
        assertThrows(QueueFailure::class.java) { sources.selection("source", manga.reference.id, listOf("new")) }
        sources.details("source", manga.reference.id)
        assertEquals(2, details)
        val entry = sources.addToLibrary("source", manga.reference.id)
        assertEquals(60_000L, repository.entry(entry.identity)?.snapshot?.chaptersObtainedAt)
        time = 65_000
        val saved = sources.libraryDetails("source", manga.reference.id, true, CatalogPart.DETAILS)
        assertEquals("Updated", saved.manga.title)
        assertEquals(original.details.chapters, saved.chapters)
        assertEquals(saved, repository.entry(entry.identity)?.snapshot?.details)
        assertEquals(60_000L, repository.entry(entry.identity)?.snapshot?.chaptersObtainedAt)
        time = 70_000
        sources.refreshLibraryEntry(entry.libraryId, entry.bindingRevision, CatalogPart.CHAPTERS)
        val refreshedEntry = repository.entry(entry.identity)
        val refreshed = refreshedEntry?.snapshot
        assertEquals(70_000L, refreshed?.chaptersObtainedAt)
        assertEquals(chapters.details.chapters, refreshedEntry?.sourceSnapshot?.details?.chapters)
        // The chapters the source stopped listing stay in the library, unavailable.
        assertEquals(original.details.chapters + chapters.details.chapters, refreshed?.details?.chapters)
    }

    @Test
    fun `opening checks saved chapters against the installed revision and ttl`() {
        val database = PersistenceFixture(directory.resolve("revalidate.sqlite")).also { it.installFixtureSource() }
        val repository = BusinessRepositories(database)
        val sources = sources(repository)
        sources.saveCatalogCacheSettings(CatalogCacheSettings(30, 1))
        val management = ManagementService(repository, repository, sources, DownloadService(repository, repository, sources), repository)
        val saved = repository.add(CatalogSnapshot(MangaDetails(manga, listOf(chapter), "old-revision"), time))

        // Inside the TTL nothing is queried, even with another installed revision.
        assertFalse(management.resolveLibrary("source", saved.libraryId).chaptersNeedRefresh)
        time = 60_000
        assertTrue(management.resolveLibrary("source", saved.libraryId).chaptersNeedRefresh)
        assertEquals(0, runnerSourceCalls)
        val rebound = sources.refreshLibraryEntry(saved.libraryId, saved.bindingRevision, CatalogPart.CHAPTERS, ifChaptersStale = true)
        assertEquals("fixture-a", rebound.snapshot.details.sourceRevision)
        assertEquals(1, details)
        assertTrue(partials.isEmpty())
        assertEquals(listOf(chapter), sources.librarySelection(saved.libraryId, saved.bindingRevision, listOf("chapter")).chapters)

        time = 119_999
        assertFalse(management.resolveLibrary("source", saved.libraryId).chaptersNeedRefresh)
        sources.refreshLibraryEntry(saved.libraryId, saved.bindingRevision, CatalogPart.CHAPTERS, ifChaptersStale = true)
        assertTrue(partials.isEmpty())

        time = 120_000
        assertTrue(management.resolveLibrary("source", saved.libraryId).chaptersNeedRefresh)
        val refreshed = sources.refreshLibraryEntry(saved.libraryId, saved.bindingRevision, CatalogPart.CHAPTERS, ifChaptersStale = true)
        assertEquals(time, refreshed.snapshot.chaptersObtainedAt)
        val chapterIds =
            refreshed.sourceSnapshot.details.chapters
                .map { it.reference.id }
        assertEquals(listOf("new"), chapterIds)
        // The chapter the source no longer lists stays in the durable list, unavailable.
        assertEquals(
            listOf("chapter", "new"),
            refreshed.snapshot.details.chapters
                .map { it.reference.id },
        )
        assertFalse(refreshed.availableAtSource("chapter"))
        assertTrue(refreshed.availableAtSource("new"))
        assertEquals(listOf(false to true), partials)
        assertFalse(management.resolveLibrary("source", saved.libraryId).chaptersNeedRefresh)
    }

    @Test
    fun `a download after a source update reads the work again once and is admitted`() {
        val database = PersistenceFixture(directory.resolve("updated.sqlite")).also { it.installFixtureSource() }
        val repository = BusinessRepositories(database)
        val sources = sources(repository)
        val downloads = DownloadService(repository, repository, sources)
        val old = chapter.copy(reference = chapter.reference.copy(json = """{"id":"chapter","layout":"old"}"""))
        val saved = repository.add(CatalogSnapshot(MangaDetails(manga, listOf(old), "old-revision"), time))
        assertTrue(sources.outdated(saved))

        val job = downloads.submitLibrary(saved.libraryId, saved.bindingRevision, listOf("chapter")).single()
        assertEquals("fixture-a", job.sourceRevision)
        assertEquals(chapter.reference, job.chapterReference)
        assertEquals(1, details)
        assertTrue(partials.isEmpty())

        val renewed = checkNotNull(repository.entryById(saved.libraryId))
        assertFalse(sources.outdated(renewed))
        assertEquals(saved.bindingRevision, renewed.bindingRevision)
        downloads.submitLibrary(saved.libraryId, saved.bindingRevision, listOf("chapter"))
        assertEquals(1, details, "a work the installed revision read is not queried again")

        // A chapter the source no longer lists is still refused, without a partial admission.
        assertEquals(
            "CATALOG_EXPIRED",
            assertThrows(QueueFailure::class.java) {
                downloads.submitLibrary(saved.libraryId, saved.bindingRevision, listOf("chapter", "missing"))
            }.code,
        )
        assertEquals(1, repository.jobs().size)
    }

    @Test
    fun `a download by the source identity also reads an outdated work again`() {
        val database = PersistenceFixture(directory.resolve("identity.sqlite")).also { it.installFixtureSource() }
        val repository = BusinessRepositories(database)
        val sources = sources(repository)
        val downloads = DownloadService(repository, repository, sources)
        repository.add(CatalogSnapshot(MangaDetails(manga, listOf(chapter), "old-revision"), time))

        assertEquals("fixture-a", downloads.submit("source", manga.reference.id, listOf("chapter")).single().sourceRevision)
        assertEquals(1, details)
    }

    @Test
    fun `refreshing one part of a work after a source update reads both`() {
        for (part in listOf(CatalogPart.CHAPTERS, CatalogPart.DETAILS)) {
            details = 0
            val database = PersistenceFixture(directory.resolve("$part.sqlite")).also { it.installFixtureSource() }
            val repository = BusinessRepositories(database)
            val sources = sources(repository)
            val saved = repository.add(CatalogSnapshot(MangaDetails(manga, listOf(chapter), "old-revision"), time))
            time += 1_000

            val refreshed = sources.refreshLibraryEntry(saved.libraryId, saved.bindingRevision, part)
            assertEquals("fixture-a", refreshed.snapshot.details.sourceRevision)
            assertEquals(time, refreshed.snapshot.chaptersObtainedAt)
            assertEquals(1, details)
            assertTrue(partials.isEmpty())
        }
    }

    @Test
    fun `opening revalidates only a due work past the ttl, wholly when its status is skipped`() {
        val database = PersistenceFixture(directory.resolve("eligible.sqlite")).also { it.installFixtureSource() }
        val repository = BusinessRepositories(database)
        val checks = database.bean<ChapterCheckStore>()
        val sources = sources(repository, checks = checks)
        sources.saveCatalogCacheSettings(CatalogCacheSettings(30, 1))
        time = 1_800_000_000_000L
        val saved = repository.add(CatalogSnapshot(MangaDetails(manga, listOf(chapter), "fixture-a"), time))
        val today = LocalDate.ofInstant(Instant.ofEpochMilli(time), ZoneOffset.UTC)
        checks.saveSchedule(checks.schedule(saved.libraryId).copy(predictedDate = today.plusDays(1)))

        time += 10 * 60_000L
        assertNull(sources.chapterRefreshPart(checkNotNull(repository.entryById(saved.libraryId))), "not due yet")
        checks.saveSchedule(checks.schedule(saved.libraryId).copy(predictedDate = today))
        assertEquals(CatalogPart.CHAPTERS, sources.chapterRefreshPart(checkNotNull(repository.entryById(saved.libraryId))))

        val hiatus =
            repository.add(
                CatalogSnapshot(
                    MangaDetails(manga.copy(reference = manga.reference.copy(id = "hiatus"), status = "hiatus"), emptyList(), "fixture-a"),
                    time,
                ),
            )
        checks.saveSchedule(checks.schedule(hiatus.libraryId).copy(predictedDate = today))
        time += 10 * 60_000L
        assertEquals(CatalogPart.ALL, sources.chapterRefreshPart(checkNotNull(repository.entryById(hiatus.libraryId))))
        checks.saveSettings(checks.settings().copy(skipHiatus = false))
        assertEquals(CatalogPart.CHAPTERS, sources.chapterRefreshPart(checkNotNull(repository.entryById(hiatus.libraryId))))
        assertEquals(0, runnerSourceCalls)
    }

    private fun sources(
        repository: BusinessRepositories,
        covers: LibraryCoverService? = null,
        checks: ChapterCheckStore? = null,
    ): SourceService =
        SourceService(
            runtime,
            repository,
            MemoryTransientCatalog({
                time
            }),
            repository,
            {
                time
            },
            repository,
            repository,
            installations =
                SourceRepositories(
                    PersistenceFixture(directory.resolve("business.sqlite")).also {
                        it.installFixtureSource()
                    },
                ),
            covers = covers,
            checks = checks,
            zone = ZoneOffset.UTC,
        )

    @Test
    fun `library covers are captured on add replaced when their address changes and deleted with the entry`() {
        val database =
            PersistenceFixture(directory.resolve("covers.sqlite")).also { it.installFixtureSource() }
        val repository = BusinessRepositories(database)
        val covers = LibraryCoverService(runtime, repository, database.bean<LibraryCoverStore>())
        val sources = sources(repository, covers)
        currentCover = "https://example.test/a.png"
        sources.search("source", 1, "query", emptyMap())
        sources.details("source", manga.reference.id)
        val entry = sources.addToLibrary("source", manga.reference.id)
        val first = covers.stored(entry.libraryId)!!
        assertEquals("https://example.test/a.png", first.sourceCoverUrl)
        val management =
            ManagementService(repository, repository, sources, DownloadService(repository, repository, sources), repository, covers)
        val firstUrl = "/api/library/entries/${entry.libraryId}/cover?v=${first.version}"
        assertEquals(firstUrl, management.library().single().coverUrl)
        assertEquals(firstUrl, management.libraryEntryById(entry.libraryId).manga.coverUrl)
        assertEquals(1, coverCalls)
        sources.libraryDetails("source", manga.reference.id, true)
        assertEquals(1, coverCalls)
        currentCover = "https://example.test/b.png"
        coverBytes = byteArrayOf(2)
        sources.libraryDetails("source", manga.reference.id, true)
        val second = covers.stored(entry.libraryId)!!
        assertEquals(2, coverCalls)
        assertEquals("https://example.test/b.png", second.sourceCoverUrl)
        assertEquals("/api/library/entries/${entry.libraryId}/cover?v=${second.version}", management.library().single().coverUrl)
        assertTrue(first.sha256 != second.sha256)
        currentCover = "https://example.test/c.png"
        coverFails = true
        assertEquals("https://example.test/c.png", sources.libraryDetails("source", manga.reference.id, true).manga.coverUrl)
        assertEquals(second, covers.stored(entry.libraryId))
        sources.removeFromLibrary("source", manga.reference.id)
        assertEquals(null, covers.stored(entry.libraryId))
        assertTrue(Files.list(directory.resolve("covers.sqlite-covers")).use { it.toList() }.isEmpty())
        val readded = sources.addToLibrary("source", manga.reference.id)
        assertEquals(null, covers.stored(readded.libraryId))
        coverFails = false
        sources.removeLibraryEntry(readded.libraryId)
        assertEquals("LIBRARY_NOT_FOUND", assertThrows(SourceFailure::class.java) { covers.serve(readded.libraryId) }.code)
    }

    @Test
    fun `discovery stays temporary while library and admitted jobs have independent durable lifetimes`() {
        val path = directory.resolve("business.sqlite")
        val database = PersistenceFixture(path).also { it.installFixtureSource() }
        val repository = BusinessRepositories(database)
        val sources = sources(repository)
        val downloads = DownloadService(repository, repository, sources)
        val management = ManagementService(repository, repository, sources, downloads, repository)
        repeat(10) {
            sources.search("source", 1, "$it", emptyMap())
            sources.details("source", manga.reference.id)
        }
        assertEquals(10, searches)
        assertEquals(1, details)
        assertEquals(0L, database.persistence.db.read { MangasTable.selectAll().count() })
        assertEquals(0L, database.persistence.db.read { ChaptersTable.selectAll().count() })
        val admitted = downloads.submit("source", manga.reference.id, listOf("chapter")).single()
        assertTrue(sources.library().isEmpty())
        assertFalse(management.job(admitted.id).inLibrary)
        val entry = sources.addToLibrary("source", manga.reference.id)
        assertEquals(entry, sources.addToLibrary("source", manga.reference.id))
        assertEquals(1, repository.jobs().size)
        assertTrue(management.job(admitted.id).inLibrary)
        sources.removeFromLibrary("source", manga.reference.id)
        assertFalse(management.job(admitted.id).inLibrary)
        time = 31 * 60_000
        assertEquals("CATALOG_EXPIRED", assertThrows(SourceFailure::class.java) { sources.addToLibrary("source", manga.reference.id) }.code)
        val reopened = BusinessRepositories(PersistenceFixture(path))
        val restarted = sources(reopened)
        val newDownloads = DownloadService(reopened, reopened, restarted)
        val projected = ManagementService(reopened, reopened, restarted, newDownloads, reopened).job(admitted.id)
        assertEquals("Title", projected.mangaTitle)
        assertEquals("Chapter", projected.chapterName)
        assertFalse(projected.inLibrary)
        assertEquals(manga, reopened.job(admitted.id)?.mangaSnapshot)
        assertEquals(chapter.reference, reopened.job(admitted.id)?.chapterReference)
    }

    @Test
    fun `a job whose files were removed stays in the history without its output and can be downloaded again`() {
        val repository = BusinessRepositories(PersistenceFixture(directory.resolve("removed.sqlite")).also { it.installFixtureSource() })
        val sources = sources(repository)
        val downloads = DownloadService(repository, repository, sources)
        val management = ManagementService(repository, repository, sources, downloads, repository)
        sources.search("source", 1, "query", emptyMap())
        sources.details("source", manga.reference.id)
        val admitted = downloads.submit("source", manga.reference.id, listOf("chapter")).single()
        assertTrue(repository.updateJob(admitted.copy(status = JobStatus.COMPLETED, outputFileCount = 3)))
        val chapter = repository.downloadedBy(checkNotNull(repository.job(admitted.id)))
        val completed = management.job(admitted.id)
        assertEquals(chapter.relativePath, completed.outputPath)
        assertEquals(3, completed.outputFileCount)
        assertFalse(completed.outputRemoved)

        assertTrue(repository.delete(chapter.id, chapter.relativePath))
        val removed = management.job(admitted.id)
        assertTrue(removed.outputRemoved)
        assertEquals(null, removed.outputPath)
        assertEquals(0, removed.outputFileCount)
        assertEquals("COMPLETED", removed.status)
        // The snapshot has only unfinished jobs; the history keeps the finished one.
        assertTrue(management.snapshot().jobs.isEmpty())
        assertEquals(removed, management.history(1, 20, null).jobs.single())

        val again = downloads.submit("source", manga.reference.id, listOf("chapter")).single()
        assertTrue(again.id != admitted.id)
        assertEquals(JobStatus.QUEUED, again.status)
        assertEquals(2, repository.jobs().size)
        assertFalse(management.job(again.id).outputRemoved)
    }

    @Test
    fun `the history lists the newest admission first and the snapshot only unfinished jobs`() {
        val repository = BusinessRepositories(PersistenceFixture(directory.resolve("order.sqlite")).also { it.installFixtureSource() })
        val sources = sources(repository)
        val downloads = DownloadService(repository, repository, sources, now = { time })
        val management = ManagementService(repository, repository, sources, downloads, repository)
        sources.search("source", 1, "query", emptyMap())
        sources.details("source", manga.reference.id)
        val older = downloads.submit("source", manga.reference.id, listOf("chapter")).single()
        assertTrue(repository.updateJob(older.copy(status = JobStatus.COMPLETED, outputFileCount = 1)))
        time += 1_000
        val newer = downloads.submit("source", manga.reference.id, listOf("chapter")).single()

        val history = management.history(1, 20, null)
        assertEquals(listOf(newer.id, older.id), history.jobs.map { it.id })
        assertEquals(2, history.total)
        assertEquals(1, history.unfinished)
        assertEquals(1, history.completed)
        assertEquals(1, history.finished)
        assertEquals(listOf(newer.id), management.snapshot().jobs.map { it.id })
        assertEquals(listOf(older.id), management.history(2, 1, null).jobs.map { it.id })
        // A finished job still shows its pages.
        repository.replacePages(newer.id, listOf(DownloadPage(newer.id, "p0", 0, chapter.reference, PageStatus.COMPLETE)))
        assertTrue(repository.updateJob(checkNotNull(repository.job(newer.id)).copy(status = JobStatus.COMPLETED)))
        assertEquals(
            1,
            management
                .history(1, 20, null)
                .jobs
                .first()
                .completedPages,
        )
    }

    @Test
    fun `policy updates persist without querying and expired selections never partially admit`() {
        val repository = BusinessRepositories(PersistenceFixture(directory.resolve("business.sqlite")))
        val sources = sources(repository)
        val downloads = DownloadService(repository, repository, sources)
        sources.search("source", 1, "query", emptyMap())
        sources.details("source", manga.reference.id)
        sources.addToLibrary("source", manga.reference.id)
        sources.saveCatalogCacheSettings(CatalogCacheSettings(30, 45))
        assertEquals(1, details)
        assertEquals(1, searches)
        sources.search("source", 1, "query", emptyMap())
        sources.details("source", manga.reference.id)
        assertEquals(2, details)
        assertEquals(1, searches)
        assertEquals(CatalogCacheSettings(30, 45), repository.catalogCacheSettings())
        assertEquals(
            "CATALOG_EXPIRED",
            assertThrows(QueueFailure::class.java) {
                downloads.submit("source", manga.reference.id, listOf("chapter", "missing"))
            }.code,
        )
        assertTrue(repository.jobs().isEmpty())
        sources.removeFromLibrary("source", manga.reference.id)
        time = 46 * 60_000
        assertEquals(
            "CATALOG_EXPIRED",
            assertThrows(QueueFailure::class.java) {
                downloads.submit("source", manga.reference.id, listOf("chapter"))
            }.code,
        )
        assertTrue(repository.jobs().isEmpty())
        sources.search("source", 1, "query", emptyMap())
        sources.details("source", manga.reference.id)
        assertEquals(1, downloads.submit("source", manga.reference.id, listOf("chapter")).size)
        sources.saveCatalogCacheSettings(CatalogCacheSettings(10, 45))
        assertEquals(1, repository.jobs().size)
    }

    @Test
    fun `blank search text is rejected before the cache and runtime`() {
        val sources =
            sources(BusinessRepositories(PersistenceFixture(directory.resolve("blank.sqlite")).also { it.installFixtureSource() }))
        for (query in listOf("", "   ", "\t\n")) {
            val failure = assertThrows(SourceFailure::class.java) { sources.search("source", 1, query, emptyMap()) }
            assertEquals("QUERY_REQUIRED", failure.code)
        }
        assertEquals(0, searches)
    }

    @Test
    fun `a catalog search uses its request id as the runtime operation and can be cancelled`() {
        val sources =
            sources(BusinessRepositories(PersistenceFixture(directory.resolve("cancel.sqlite")).also { it.installFixtureSource() }))
        sources.search("source", 1, "one", emptyMap(), requestId = "request-1")
        sources.search("source", 1, "two", emptyMap())
        assertEquals("request-1", operationIds.first())
        assertEquals(1, operationIds.count { it == null })
        sources.cancelSearch("request-1")
        cancelFails = true
        sources.cancelSearch("request-2")
        // A search waiting for a person keeps its operation, and so the verification.
        sources.cancelSearch("request-verifying")
        assertEquals(listOf("request-1", "request-2"), cancelled)
        assertEquals("INVALID_ARGUMENT", assertThrows(SourceFailure::class.java) { sources.cancelSearch("bad id") }.code)
        assertEquals(
            "INVALID_ARGUMENT",
            assertThrows(SourceFailure::class.java) { sources.search("source", 1, "three", emptyMap(), requestId = "bad id") }.code,
        )
    }

    @Test
    fun `the session the first search opens keeps its results selectable for details and the library`() {
        val repository =
            BusinessRepositories(PersistenceFixture(directory.resolve("first-session.sqlite")).also { it.installFixtureSource() })
        val sources = sources(repository)
        opens = SourceSession("session", "source", 1, 1, "UNVALIDATED", "fixture-a")

        // The first search of the source opens its session; the queue tick mirrors it afterwards.
        sources.search("source", 1, "query", emptyMap())
        sources.refreshState()
        sources.details("source", manga.reference.id)
        sources.refreshState()
        val added = sources.addToLibrary("source", manga.reference.id)
        assertEquals(manga.reference, added.snapshot.details.manga.reference)
        assertEquals(1, searches)
        assertEquals(1, details)
        assertNotNull(sources.cachedDetails("source", manga.reference.id))

        // A new generation of the session is still a new identity that isolates the results.
        liveSessions = listOf(liveSessions.single().copy(generation = 2, revision = 2))
        sources.refreshState()
        assertNull(sources.cachedDetails("source", manga.reference.id))
    }
}
