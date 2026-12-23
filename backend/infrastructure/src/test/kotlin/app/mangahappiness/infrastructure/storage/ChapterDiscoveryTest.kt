package app.mangahappiness.infrastructure.storage

import app.mangahappiness.application.SourceFailure
import app.mangahappiness.application.SourceRuntime
import app.mangahappiness.application.models.RuntimeState
import app.mangahappiness.application.models.UpdateDownloadState
import app.mangahappiness.application.services.DownloadService
import app.mangahappiness.application.services.ManagementService
import app.mangahappiness.application.services.ReadingProgressService
import app.mangahappiness.application.services.SourceService
import app.mangahappiness.application.stores.PersonalLibraryStore
import app.mangahappiness.application.stores.ReadingProgressStore
import app.mangahappiness.application.stores.UserStore
import app.mangahappiness.domain.models.catalog.CatalogPart
import app.mangahappiness.domain.models.catalog.CatalogSnapshot
import app.mangahappiness.domain.models.catalog.Chapter
import app.mangahappiness.domain.models.catalog.ChapterNumber
import app.mangahappiness.domain.models.catalog.Manga
import app.mangahappiness.domain.models.catalog.MangaDetails
import app.mangahappiness.domain.models.catalog.MangaPage
import app.mangahappiness.domain.models.download.DownloadOrigin
import app.mangahappiness.domain.models.download.JobStatus
import app.mangahappiness.domain.models.library.DiscoveryOrigin
import app.mangahappiness.domain.models.progress.ChapterIdentity
import app.mangahappiness.domain.models.progress.ChapterStatus
import app.mangahappiness.domain.models.progress.NextReading
import app.mangahappiness.domain.models.progress.ProgressChange
import app.mangahappiness.domain.models.progress.ReadingPosition
import app.mangahappiness.domain.models.progress.ReadingState
import app.mangahappiness.domain.models.source.SourceDescriptor
import app.mangahappiness.domain.models.source.SourceReference
import app.mangahappiness.domain.models.user.User
import app.mangahappiness.domain.models.user.UserRole
import app.mangahappiness.domain.models.user.Username
import app.mangahappiness.infrastructure.storage.exposed.BusinessDatabase
import app.mangahappiness.infrastructure.storage.exposed.adapters.ChapterUpdateEvents
import app.mangahappiness.infrastructure.storage.exposed.adapters.ChapterUpdatePersistenceAdapter
import app.mangahappiness.infrastructure.storage.exposed.tables.ChapterDiscoveriesTable
import app.mangahappiness.infrastructure.storage.exposed.tables.ChapterDiscoveryItemsTable
import app.mangahappiness.infrastructure.storage.exposed.tables.DomainEventsTable
import app.mangahappiness.infrastructure.storage.exposed.tables.ServerLibraryChaptersTable
import org.jetbrains.exposed.v1.core.SortOrder
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.lang.reflect.Proxy
import java.nio.file.Path
import java.util.UUID

@WithPersistence
class ChapterDiscoveryTest {
    @TempDir lateinit var directory: Path
    private var time = 1_000L
    private val manga = Manga(SourceReference("toon", "42", """{"id":"42"}"""), "Obra")

    /** The chapters the fixture source lists right now, newest first. */
    private var listed = listOf(chapter("c2", "2"), chapter("c1", "1"))

    private fun chapter(
        id: String,
        number: String?,
        name: String = "Capítulo ${number ?: id}",
    ) = Chapter(SourceReference("toon", id, """{"id":"$id"}"""), manga.reference.id, name, number)

    private val runtime =
        Proxy.newProxyInstance(SourceRuntime::class.java.classLoader, arrayOf(SourceRuntime::class.java)) { _, method, _ ->
            when (method.name) {
                "sources" -> listOf(SourceDescriptor("toon", "Toon", "pt-br", "1.0.0", emptyMap(), "fixture-a"))
                "state" -> RuntimeState(emptyList(), emptyList())
                "filters" -> emptyList<Any>()
                "savePreferences" -> emptyMap<String, Any?>()
                "search" -> MangaPage(listOf(manga), 1, false)
                "details", "updateDetails" -> MangaDetails(manga, listed, "fixture-a")
                else -> error("unexpected runtime call ${method.name}")
            }
        } as SourceRuntime

    private data class LibraryChapterRow(
        val chapterId: String,
        val firstSeenAt: Long,
        val supersededBy: String?,
    )

    /** Reads `server_library_chapters` rows of the business database. */
    private class LibraryChapterRows(
        private val db: BusinessDatabase,
    ) {
        fun countByLibraryId(libraryId: String): Int =
            db.read {
                ServerLibraryChaptersTable
                    .selectAll()
                    .where { ServerLibraryChaptersTable.libraryId eq libraryId }
                    .count()
                    .toInt()
            }

        fun findAllByLibraryIdOrderByPositionAsc(libraryId: String): List<LibraryChapterRow> =
            db.read {
                ServerLibraryChaptersTable
                    .selectAll()
                    .where { ServerLibraryChaptersTable.libraryId eq libraryId }
                    .orderBy(ServerLibraryChaptersTable.position to SortOrder.ASC)
                    .map {
                        LibraryChapterRow(
                            it[ServerLibraryChaptersTable.chapterId],
                            it[ServerLibraryChaptersTable.firstSeenAt],
                            it[ServerLibraryChaptersTable.supersededBy],
                        )
                    }
            }
    }

    private data class DiscoveryRow(
        val discoveryId: String,
        val origin: String,
        val runId: String?,
        val automationState: String,
    )

    /** Reads `chapter_discoveries` rows of the business database. */
    private class DiscoveryRows(
        private val db: BusinessDatabase,
    ) {
        fun count(): Long = db.read { ChapterDiscoveriesTable.selectAll().count() }

        fun findAll(): List<DiscoveryRow> =
            db.read {
                ChapterDiscoveriesTable.selectAll().orderBy(ChapterDiscoveriesTable.id to SortOrder.ASC).map {
                    DiscoveryRow(
                        it[ChapterDiscoveriesTable.discoveryId],
                        it[ChapterDiscoveriesTable.origin],
                        it[ChapterDiscoveriesTable.runId],
                        it[ChapterDiscoveriesTable.automationState],
                    )
                }
            }
    }

    private data class DiscoveryItemRow(
        val chapterId: String,
        val numberCanonical: String?,
    )

    /** Reads `chapter_discovery_items` rows of the business database. */
    private class DiscoveryItemRows(
        private val db: BusinessDatabase,
    ) {
        fun findAllByDiscoveryIdOrderByIdAsc(discoveryId: String): List<DiscoveryItemRow> =
            db.read {
                ChapterDiscoveryItemsTable
                    .selectAll()
                    .where { ChapterDiscoveryItemsTable.discoveryId eq discoveryId }
                    .orderBy(ChapterDiscoveryItemsTable.id to SortOrder.ASC)
                    .map { DiscoveryItemRow(it[ChapterDiscoveryItemsTable.chapterId], it[ChapterDiscoveryItemsTable.numberCanonical]) }
            }
    }

    private data class DomainEventRow(
        val kind: String,
        val subjectKey: String,
        val libraryId: String?,
    )

    /** Reads `domain_events` rows of the business database. */
    private class DomainEventRows(
        private val db: BusinessDatabase,
    ) {
        fun findAll(): List<DomainEventRow> =
            db.read {
                DomainEventsTable.selectAll().orderBy(DomainEventsTable.id to SortOrder.ASC).map {
                    DomainEventRow(it[DomainEventsTable.kind], it[DomainEventsTable.subjectKey], it[DomainEventsTable.libraryId])
                }
            }
    }

    private inner class Context(
        now: () -> Long = System::currentTimeMillis,
    ) {
        val database =
            PersistenceFixture(
                directory.resolve("discovery-${UUID.randomUUID()}.sqlite"),
                now = now,
            ).also { it.installFixtureSource("toon") }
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
        val chapters = LibraryChapterRows(database.persistence.db)
        val discoveries = DiscoveryRows(database.persistence.db)
        val items = DiscoveryItemRows(database.persistence.db)
        val events = DomainEventRows(database.persistence.db)
        val updates = ChapterUpdatePersistenceAdapter(database.persistence.db)
        val updateEvents = database.bean<ChapterUpdateEvents>()
        val personal = database.bean<PersonalLibraryStore>()

        fun add(): String {
            sources.search("toon", 1, "obra", emptyMap())
            sources.details("toon", manga.reference.id)
            return sources.addToLibrary("toon", manga.reference.id).libraryId
        }

        fun user(name: String): String {
            val user = User(UUID.randomUUID().toString(), Username.parse(name), UserRole.READER, false, 1, 1, 1)
            database.bean<UserStore>().create(user, "hash")
            return user.id
        }
    }

    @Test
    fun `feed keeps the version the catalog advanced to when older versions reappear`() {
        val context = Context(now = { time })
        val work = context.add()
        val owner = context.user("ana")
        val other = context.user("bia")
        context.personal.add(owner, setOf(work))
        assertTrue(
            context.updates
                .page(owner, null, 30, emptySet())
                .items
                .isEmpty(),
        )

        val baseline = listed
        val original = chapter("c3", "3")
        val later = chapter("c4", "4")
        listed = listOf(later, original) + baseline
        context.sources.checkLibraryEntry(work, DiscoveryOrigin.SCHEDULED, "run-1")
        assertEquals(1L, context.updateEvents.revision(owner))
        assertEquals(0L, context.updateEvents.revision(other))
        val initial = context.updates.page(owner, null, 30, emptySet()).items
        assertEquals(setOf("c3", "c4"), initial.map { it.chapterId }.toSet())
        assertTrue(
            context.updates
                .page(other, null, 30, emptySet())
                .items
                .isEmpty(),
        )

        val repost = chapter("c3v2", "3")
        time += 1_000
        listed = listOf(later, repost) + baseline
        assertNull(context.sources.checkLibraryEntry(work, DiscoveryOrigin.SCHEDULED, "run-2"))
        val advanced = context.updates.page(owner, null, 30, emptySet()).items
        assertEquals(listOf("c3v2", "c4"), advanced.map { it.chapterId })
        assertEquals(time, advanced.first().discoveredAt)
        assertEquals(2L, context.updateEvents.revision(owner))
        assertEquals(initial.single { it.chapterId == "c3" }.chapterKey, advanced.first().chapterKey)

        for (versions in listOf(listOf(repost), listOf(original), listOf(repost, original))) {
            time += 1_000
            listed = listOf(later) + versions + baseline
            assertNull(context.sources.checkLibraryEntry(work, DiscoveryOrigin.SCHEDULED, "another-run"))
            val items = context.updates.page(owner, null, 30, emptySet()).items
            assertEquals(advanced, items.map { it.copy(availableAtSource = true) })
            assertEquals(repost in versions, items.first().availableAtSource)
            assertEquals(2L, context.updateEvents.revision(owner))
        }
        context.personal.add(other, setOf(work))
        assertEquals(advanced, context.updates.page(other, null, 30, emptySet()).items)
        context.personal.remove(owner, work)
        assertTrue(
            context.updates
                .page(owner, null, 30, emptySet())
                .items
                .isEmpty(),
        )
    }

    @Test
    fun `feed filters before paging and resolves job state from the chapter key`() {
        val context = Context(now = { time })
        val work = context.add()
        val owner = context.user("ana")
        val other = context.user("bia")
        context.personal.add(owner, setOf(work))
        context.personal.add(other, setOf(work))
        val third = chapter("c3", "3")
        val fourth = chapter("c4", "4")
        val start = listed
        listed = listOf(fourth, third) + start
        context.sources.checkLibraryEntry(work, DiscoveryOrigin.SCHEDULED, "run-1")
        val page = context.updates.page(owner, null, 1, emptySet())
        val earlier =
            context.updates
                .page(owner, checkNotNull(page.next), 1, emptySet())
                .items
                .single()
        assertEquals(setOf("c3", "c4"), setOf(page.items.single().chapterId, earlier.chapterId))
        val progress = context.database.bean<ReadingProgressStore>()
        progress.save(owner, ChapterIdentity("toon", "42", earlier.chapterId), ProgressChange.Position(ReadingPosition(3, 1, 2)), 0)
        val onlyStarted = setOf(ChapterStatus.STARTED)
        assertEquals(
            earlier.chapterId,
            context.updates
                .page(owner, null, 1, onlyStarted)
                .items
                .single()
                .chapterId,
        )
        assertTrue(
            context.updates
                .page(other, null, 1, onlyStarted)
                .items
                .isEmpty(),
        )

        time += 1_000
        listed = listOf(chapter("c5", "5")) + listed
        context.sources.checkLibraryEntry(work, DiscoveryOrigin.SCHEDULED, "run-2")
        assertEquals(
            earlier.chapterId,
            context.updates
                .page(owner, checkNotNull(page.next), 1, emptySet())
                .items
                .single()
                .chapterId,
        )

        val service = DownloadService(context.repositories, context.repositories, context.sources)
        val binding = context.sources.libraryEntryById(work).bindingRevision

        fun admit() = service.submitLibrary(work, binding, listOf("c3")).single()

        fun state() =
            context.updates
                .page(owner, null, 30, emptySet())
                .items
                .single { it.chapterId == "c3" }
                .downloadState
        val cancelled = admit()
        assertEquals(UpdateDownloadState.QUEUED, state())
        assertEquals(3L, context.updateEvents.revision(owner))
        service.cancel(cancelled.id)
        assertEquals(UpdateDownloadState.NOT_DOWNLOADED, state())
        assertEquals(4L, context.updateEvents.revision(owner))
        val failed = admit()
        assertTrue(context.repositories.updateJob(failed.copy(status = JobStatus.FAILED, errorCode = "FIXTURE_FAILURE")))
        assertEquals(UpdateDownloadState.NOT_DOWNLOADED, state())
        assertEquals(6L, context.updateEvents.revision(owner))
        context.downloaded("download-c3", third, work, time)
        admit()
        assertEquals(UpdateDownloadState.DOWNLOADED, state())
    }

    @Test
    fun `a rolled back change leaves the account update revision alone`() {
        val context = Context()
        val work = context.add()
        val owner = context.user("ana")
        context.personal.add(owner, setOf(work))
        assertThrows(IllegalStateException::class.java) {
            context.database.write {
                context.updateEvents.changed(work)
                assertEquals(0L, context.updateEvents.revision(owner))
                error("Force rollback")
            }
        }
        assertEquals(0L, context.updateEvents.revision(owner))
    }

    @Test
    fun `a work added to the library is a baseline without discoveries`() {
        val context = Context()
        val id = context.add()
        assertEquals(2, context.chapters.countByLibraryId(id))
        assertTrue(context.discoveries.findAll().isEmpty())
        assertTrue(context.events.findAll().isEmpty())
    }

    @Test
    fun `opening a stale work records a manual discovery with its event`() {
        val context = Context()
        val id = context.add()
        val entry = context.sources.libraryEntryById(id)
        time += 60 * 60_000
        listed = listOf(chapter("c3", "3,0")) + listed
        context.sources.refreshLibraryEntry(id, entry.bindingRevision, CatalogPart.CHAPTERS, ifChaptersStale = true)

        val discovery = context.discoveries.findAll().single()
        assertEquals("MANUAL", discovery.origin)
        assertEquals("PENDING", discovery.automationState)
        val item = context.items.findAllByDiscoveryIdOrderByIdAsc(discovery.discoveryId).single()
        assertEquals("c3", item.chapterId)
        assertEquals("3", item.numberCanonical)
        val event = context.events.findAll().single()
        assertEquals("chapters.discovered", event.kind)
        assertEquals(discovery.discoveryId, event.subjectKey)
        assertEquals(id, event.libraryId)
    }

    @Test
    fun `a check returns its discovery and a second identical refresh discovers nothing`() {
        val context = Context()
        val id = context.add()
        listed = listOf(chapter("c3", "3")) + listed
        val first = context.sources.checkLibraryEntry(id, DiscoveryOrigin.SCHEDULED, "run-1")
        assertNotNull(first)
        assertEquals(listOf("c3"), first!!.chapters.map { it.reference.id })
        assertEquals(
            "run-1",
            context.discoveries
                .findAll()
                .single()
                .runId,
        )
        assertNull(context.sources.checkLibraryEntry(id, DiscoveryOrigin.SCHEDULED, "run-2"))
        assertEquals(1, context.discoveries.count())
    }

    @Test
    fun `a vanished chapter stays listed and cannot be selected for download`() {
        val context = Context()
        val id = context.add()
        listed = listOf(chapter("c2", "2"))
        context.sources.checkLibraryEntry(id, DiscoveryOrigin.MANUAL, null)

        val entry = context.sources.libraryEntryById(id)
        assertEquals(
            listOf("c2", "c1"),
            entry.snapshot.details.chapters
                .map { it.reference.id },
        )
        assertFalse(entry.availableAtSource("c1"))
        assertThrows(Exception::class.java) { context.sources.librarySelection(id, entry.bindingRevision, listOf("c1")) }
        assertEquals(
            listOf("c2"),
            context.sources
                .librarySelection(id, entry.bindingRevision, listOf("c2"))
                .chapters
                .map { it.reference.id },
        )
    }

    @Test
    fun `an empty list from the source is a failure that changes nothing`() {
        val context = Context()
        val id = context.add()
        listed = emptyList()
        val failure = assertThrows(SourceFailure::class.java) { context.sources.checkLibraryEntry(id, DiscoveryOrigin.SCHEDULED, null) }
        assertEquals("NO_CHAPTERS", failure.code)
        val entry = context.sources.libraryEntryById(id)
        assertTrue(entry.availableAtSource("c1") && entry.availableAtSource("c2"))
    }

    @Test
    fun `a repost carries read state, inherits the first sighting and discovers nothing`() {
        val context = Context()
        val id = context.add()
        val ana = context.user("ana")
        val bia = context.user("bia")
        val progress = context.database.bean<ReadingProgressStore>()
        progress.save(ana, ChapterIdentity("toon", "42", "c2"), ProgressChange.Complete, 0)
        progress.save(bia, ChapterIdentity("toon", "42", "c2"), ProgressChange.Position(ReadingPosition(3, 1, 2)), 0)
        val firstSeen =
            context.chapters
                .findAllByLibraryIdOrderByPositionAsc(id)
                .first { it.chapterId == "c2" }
                .firstSeenAt

        time += 5_000
        listed = listOf(chapter("c2b", "2"), chapter("c1", "1"))
        assertNull(context.sources.checkLibraryEntry(id, DiscoveryOrigin.SCHEDULED, null))

        val rows = context.chapters.findAllByLibraryIdOrderByPositionAsc(id).associateBy { it.chapterId }
        assertEquals("c2b", rows.getValue("c2").supersededBy)
        assertEquals(firstSeen, rows.getValue("c2b").firstSeenAt)
        assertEquals(ReadingState.READ, progress.chapter(ana, ChapterIdentity("toon", "42", "c2b"))?.state)
        assertEquals(ReadingState.READ, progress.chapter(ana, ChapterIdentity("toon", "42", "c2"))?.state)
        assertNull(progress.chapter(bia, ChapterIdentity("toon", "42", "c2b")))
        val entry = context.sources.libraryEntryById(id)
        assertEquals(
            listOf("c2b", "c1"),
            entry.snapshot.details.chapters
                .map { it.reference.id },
        )
        assertTrue(context.discoveries.findAll().isEmpty())
    }

    @Test
    fun `a check finishing after removal neither recreates the work nor discovers`() {
        val context = Context()
        val id = context.add()
        val entry = context.sources.libraryEntryById(id)
        context.sources.removeLibraryEntry(id)
        listed = listOf(chapter("c3", "3")) + listed
        assertFalse(context.library.refreshSnapshot(entry.identity, entry.membershipRevision, entry.snapshot).published)
        assertNull(context.library.entryById(id))
        assertTrue(context.discoveries.findAll().isEmpty())
        assertEquals(0, context.chapters.countByLibraryId(id))
    }

    @Test
    fun `library details show availability, reposts and keep reading order for every chapter`() {
        val context = Context()
        val id = context.add()
        val management =
            ManagementService(
                context.repositories,
                context.repositories,
                context.sources,
                DownloadService(context.repositories, context.repositories, context.sources),
                context.repositories,
            )
        listed = listOf(chapter("c2b", "2"))
        context.sources.checkLibraryEntry(id, DiscoveryOrigin.SCHEDULED, null)

        val view = management.libraryEntryById(id)
        val byId = view.chapters.associateBy { it.id }
        assertEquals(setOf("c2b", "c1"), byId.keys)
        assertTrue(byId.getValue("c2b").availableAtSource)
        assertFalse(byId.getValue("c1").availableAtSource)
        assertEquals(listOf("c2"), byId.getValue("c2b").replaced.map { it.id })
        // A replaced version is no longer listed by the source, so it cannot be downloaded.
        assertFalse(
            byId
                .getValue("c2b")
                .replaced
                .single()
                .availableAtSource,
        )
        assertEquals(listOf(0, 1), listOf(byId.getValue("c1").readingOrder, byId.getValue("c2b").readingOrder))
    }

    /** A downloaded chapter of [chapter], as the import records one. */
    private fun Context.downloaded(
        id: String,
        chapter: Chapter,
        libraryId: String,
        at: Long,
    ) = repositories
        .register(
            DownloadedOutputs.chapter(
                id,
                "library/manga-obra-12345678/chapter-c-$id.cbz",
                chapter.reference.id,
                libraryId = libraryId,
                createdAt = at,
                origin = DownloadOrigin.IMPORTED,
                sourceId = "toon",
                mangaId = manga.reference.id,
                number = ChapterNumber.of(chapter)?.text,
            ),
        ).chapter

    @Test
    fun `a chapter downloaded under its previous ID shows as downloaded from a previous version until the current one is`() {
        val context = Context()
        val id = context.add()
        val management =
            ManagementService(
                context.repositories,
                context.repositories,
                context.sources,
                DownloadService(context.repositories, context.repositories, context.sources),
                context.repositories,
            )
        val old = context.downloaded("job-old", chapter("c2", "2"), id, 10)
        listed = listOf(chapter("c2b", "2"), chapter("c1", "1"))
        context.sources.checkLibraryEntry(id, DiscoveryOrigin.SCHEDULED, null)
        assertTrue(context.discoveries.findAll().isEmpty())

        val current = management.libraryEntryById(id).chapters.single { it.id == "c2b" }
        assertTrue(current.downloaded)
        assertTrue(current.downloadedPreviousVersion)
        assertTrue(current.replaced.single().downloaded)
        assertFalse(
            management
                .libraryEntryById(id)
                .chapters
                .single { it.id == "c1" }
                .downloaded,
        )
        assertEquals(
            context.sources
                .libraryEntryById(id)
                .chapter("c2b")
                ?.key,
            old.chapterKey,
        )

        // A curator downloads the current version, which becomes the one read.
        context.downloaded("job-new", chapter("c2b", "2"), id, 20)
        val refreshed = management.libraryEntryById(id).chapters.single { it.id == "c2b" }
        assertTrue(refreshed.downloaded)
        assertFalse(refreshed.downloadedPreviousVersion)
    }

    @Test
    fun `after the source changes every chapter ID read chapters stay read and the next reading continues after them`() {
        listed = listOf(chapter("c3", "3"), chapter("c2", "2"), chapter("c1", "1"))
        val context = Context()
        val id = context.add()
        val ana = context.user("ana")
        val bia = context.user("bia")
        val progress = context.database.bean<ReadingProgressStore>()
        progress.markRead(ana, listOf(ChapterIdentity("toon", "42", "c1"), ChapterIdentity("toon", "42", "c2")))
        progress.save(bia, ChapterIdentity("toon", "42", "c1"), ProgressChange.Position(ReadingPosition(4, 1, 4)), 0)

        time += 5_000
        listed = listOf(chapter("obra/c3", "3"), chapter("obra/c2", "2"), chapter("obra/c1", "1"))
        assertNull(context.sources.checkLibraryEntry(id, DiscoveryOrigin.SCHEDULED, null))

        val service = ReadingProgressService(progress, context.library, context.sources, context.repositories)
        val work = service.work(ana, "toon", "42")
        assertEquals(
            setOf("obra/c1", "obra/c2"),
            work.chapters
                .filter { it.read }
                .map { it.chapter.chapterId }
                .toSet(),
        )
        val next = work.next as NextReading.Continue
        assertEquals("obra/c3", next.chapter.reference.id)
        assertNull(next.position)
        // A partial position stays with the version it was saved in.
        assertTrue(service.work(bia, "toon", "42").chapters.none { it.chapter.chapterId == "obra/c1" })
        assertEquals(ReadingState.READING, progress.chapter(bia, ChapterIdentity("toon", "42", "c1"))?.state)

        // A mark on any version applies to the chapter key: both versions are unread, then read again.
        val current = ChapterIdentity("toon", "42", "obra/c2")
        val previous = ChapterIdentity("toon", "42", "c2")
        assertTrue(progress.save(ana, current, ProgressChange.Mark(false), null).changed)
        assertEquals(ReadingState.UNREAD, progress.chapter(ana, current)?.state)
        assertEquals(ReadingState.UNREAD, progress.chapter(ana, previous)?.state)
        assertEquals(listOf(previous), progress.markRead(ana, listOf(previous)).map { it.chapter })
        assertEquals(ReadingState.READ, progress.chapter(ana, current)?.state)
        // A position saved on a read chapter changes nothing.
        val read = checkNotNull(progress.chapter(ana, current))
        assertTrue(!progress.save(ana, current, ProgressChange.Position(ReadingPosition(2, 1, 2)), read.revision).changed)
        assertEquals(ReadingState.READ, progress.chapter(ana, current)?.state)
    }

    @Test
    fun `variants of one chapter number are one row, shown by their download or else the latest name`() {
        listed = listOf(chapter("c225", "225"), chapter("c224v2", "224", "Capítulo 224v2"), chapter("c224", "224"), chapter("c223", "223"))
        val context = Context()
        val id = context.add()
        val management =
            ManagementService(
                context.repositories,
                context.repositories,
                context.sources,
                DownloadService(context.repositories, context.repositories, context.sources),
                context.repositories,
            )

        fun row() = management.libraryEntryById(id).chapters.single { it.number == "224" }

        val fresh = management.libraryEntryById(id).chapters
        assertEquals(listOf("c225", "c224v2", "c223"), fresh.map { it.id })
        assertEquals(listOf(0, 1, 2), listOf("c223", "c224v2", "c225").map { chapter -> fresh.single { it.id == chapter }.readingOrder })
        assertEquals("c224v2", row().latestVersionId)
        assertEquals(listOf("c224"), row().variants.map { it.id })
        assertTrue(row().variants.single().availableAtSource)
        assertFalse(row().downloaded)

        // Only the earlier variant is downloaded: it is shown, with the latest offered for download.
        context.downloaded("job-224", chapter("c224", "224"), id, 10)
        assertEquals("c224", row().id)
        assertTrue(row().downloaded)
        assertTrue(row().downloadedPreviousVersion)
        assertEquals("c224v2", row().latestVersionId)
        assertEquals(listOf("c224v2" to false), row().variants.map { it.id to it.downloaded })

        // The latest variant downloaded afterwards becomes the one shown.
        context.downloaded("job-224v2", chapter("c224v2", "224", "Capítulo 224v2"), id, 20)
        assertEquals("c224v2", row().id)
        assertFalse(row().downloadedPreviousVersion)
        // It took the place of the earlier one: a number has a single download.
        assertEquals(listOf("c224" to false), row().variants.map { it.id to it.downloaded })
        context.downloaded("job-224-again", chapter("c224", "224"), id, 30)
        assertEquals("c224" to true, row().id to row().downloadedPreviousVersion)
    }

    @Test
    fun `a mark on one variant of a chapter number applies to every variant and the next reading skips them`() {
        listed = listOf(chapter("c225", "225"), chapter("c224v2", "224", "Capítulo 224v2"), chapter("c224", "224"), chapter("c223", "223"))
        val context = Context()
        context.add()
        val ana = context.user("ana")
        val progress = context.database.bean<ReadingProgressStore>()
        val service = ReadingProgressService(progress, context.library, context.sources, context.repositories)

        service.markPreviousRead(ana, ChapterIdentity("toon", "42", "c224v2"))
        assertEquals(ReadingState.READ, progress.chapter(ana, ChapterIdentity("toon", "42", "c223"))?.state)
        assertNull(progress.chapter(ana, ChapterIdentity("toon", "42", "c224")))

        val latest = ChapterIdentity("toon", "42", "c224v2")
        val saved = service.complete(ana, latest, 0)
        assertTrue(saved.changed)
        assertEquals(ReadingState.READ, progress.chapter(ana, ChapterIdentity("toon", "42", "c224"))?.state)
        val next = service.work(ana, "toon", "42").next as NextReading.Continue
        assertEquals("c225", next.chapter.reference.id)

        service.mark(ana, ChapterIdentity("toon", "42", "c224"), false)
        assertEquals(ReadingState.UNREAD, progress.chapter(ana, latest)?.state)
        assertEquals("c224v2", (service.work(ana, "toon", "42").next as NextReading.Continue).chapter.reference.id)

        // Progress saved before on another variant counts for the variant shown.
        progress.markRead(ana, listOf(ChapterIdentity("toon", "42", "c224")))
        val work = service.work(ana, "toon", "42")
        assertTrue(work.chapters.single { it.chapter == latest }.read)
        assertEquals("c225", (work.next as NextReading.Continue).chapter.reference.id)
    }
}
