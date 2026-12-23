package app.mangahappiness.infrastructure.storage

import app.mangahappiness.application.AccountFailure
import app.mangahappiness.application.SourceRuntime
import app.mangahappiness.application.models.HistoryRecord
import app.mangahappiness.application.models.OpdsCompletion
import app.mangahappiness.application.models.RuntimeState
import app.mangahappiness.application.models.StatusFilter
import app.mangahappiness.application.models.StatusLookup
import app.mangahappiness.application.services.ReadingHistoryService
import app.mangahappiness.application.services.ReadingProgressService
import app.mangahappiness.application.services.SourceService
import app.mangahappiness.application.stores.PersonalLibraryStore
import app.mangahappiness.application.stores.QueueStore
import app.mangahappiness.application.stores.ReadingHistoryStore
import app.mangahappiness.application.stores.ReadingProgressStore
import app.mangahappiness.application.stores.UserStore
import app.mangahappiness.domain.models.catalog.CatalogSnapshot
import app.mangahappiness.domain.models.catalog.Chapter
import app.mangahappiness.domain.models.catalog.Manga
import app.mangahappiness.domain.models.catalog.MangaDetails
import app.mangahappiness.domain.models.download.DownloadJob
import app.mangahappiness.domain.models.download.DownloadOrigin
import app.mangahappiness.domain.models.download.JobStatus
import app.mangahappiness.domain.models.download.OutputOptions
import app.mangahappiness.domain.models.progress.ChapterIdentity
import app.mangahappiness.domain.models.progress.ChapterStatus
import app.mangahappiness.domain.models.progress.NextReading
import app.mangahappiness.domain.models.progress.ProgressChange
import app.mangahappiness.domain.models.progress.ReadingPosition
import app.mangahappiness.domain.models.progress.ReadingProgressRuleViolation
import app.mangahappiness.domain.models.progress.ReadingState
import app.mangahappiness.domain.models.source.SourceDescriptor
import app.mangahappiness.domain.models.source.SourceReference
import app.mangahappiness.domain.models.user.User
import app.mangahappiness.domain.models.user.UserRole
import app.mangahappiness.domain.models.user.Username
import app.mangahappiness.infrastructure.storage.exposed.tables.ChapterProgressTable
import app.mangahappiness.infrastructure.storage.exposed.tables.ServerLibraryEntriesTable
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.update
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir
import java.lang.reflect.Proxy
import java.nio.file.Path
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

@WithPersistence
class ReadingProgressServiceTest {
    @TempDir lateinit var directory: Path

    private val page3 = ReadingPosition(3, 1, 2)
    private val page5 = ReadingPosition(5, 2, 6)

    /** A runtime that is never asked for source work: progress only reads installations and lists. */
    private fun idleRuntime(): SourceRuntime =
        Proxy.newProxyInstance(SourceRuntime::class.java.classLoader, arrayOf(SourceRuntime::class.java)) { _, method, _ ->
            when (method.name) {
                "sources" -> listOf(SourceDescriptor("toon", "Toon", "pt-br", "1.0.0", emptyMap(), "fixture-a"))
                "state" -> RuntimeState(emptyList(), emptyList())
                else -> error("progress must not call the runtime (${method.name})")
            }
        } as SourceRuntime

    private inner class Context(
        val path: Path = directory.resolve("progress-${UUID.randomUUID()}.sqlite"),
        installed: Boolean = true,
        create: Boolean = true,
    ) {
        val database = PersistenceFixture(path).also { if (installed && create) it.installFixtureSource("toon") }
        val repositories = BusinessRepositories(database)
        val jobs = CopyOnWriteArrayList<DownloadJob>()
        val queue: QueueStore =
            object : QueueStore by repositories {
                override fun jobs() = jobs.toList()
            }
        val library = libraryRepository(database)
        val sources =
            SourceService(
                idleRuntime(),
                repositories,
                MemoryTransientCatalog(),
                queue,
                library = library,
                cacheSettings = repositories,
                installations = SourceRepositories(database),
            )
        val completions = CopyOnWriteArrayList<Pair<String, ChapterIdentity>>()
        val opdsCompletions = CopyOnWriteArrayList<Pair<ChapterIdentity, OpdsCompletion>>()
        val store = database.bean<ReadingProgressStore>()
        var readAt = 100L
        val service =
            ReadingProgressService(
                store,
                library,
                sources,
                repositories,
                completed = { user, chapter -> completions += user to chapter },
                now = { readAt },
                completedFromOpds = { _, chapter, completion -> opdsCompletions += chapter to completion },
            )
        val users = database.bean<UserStore>()
        val ana = if (create) user("ana") else ""
        val bia = if (create) user("bia") else ""

        fun user(name: String): String {
            val user = User(UUID.randomUUID().toString(), Username.parse(name), UserRole.READER, false, 1, 1, 1)
            users.create(user, "hash")
            return user.id
        }
    }

    private fun chapter(
        id: String,
        number: String?,
        source: String = "toon",
        manga: String = "42",
    ) = Chapter(SourceReference(source, id, """{"id":"$id"}"""), manga, "Chapter $id", number)

    /** Sources list newest first: c3, c2, c1. */
    private fun snapshot(
        chapters: List<Chapter> = listOf(chapter("c3", "3"), chapter("c2", "2"), chapter("c1", "1")),
        source: String = "toon",
        manga: String = "42",
    ) = CatalogSnapshot(MangaDetails(Manga(SourceReference(source, manga, """{"id":"$manga"}"""), "Work"), chapters, "fixture-a"), 100)

    private fun id(
        chapter: String,
        source: String = "toon",
        manga: String = "42",
    ) = ChapterIdentity(source, manga, chapter)

    @Test
    fun `progress belongs to one user and decides start, continue and up to date in reading order`() {
        val context = Context()
        context.library.add(snapshot())
        val start = context.service.work(context.ana, "toon", "42")
        assertEquals("c1", (start.next as NextReading.Start).chapter.reference.id)
        assertTrue(start.chapters.isEmpty())

        context.service.savePosition(context.ana, id("c1"), page3, 0)
        val partial = context.service.work(context.ana, "toon", "42").next as NextReading.Continue
        assertEquals("c1", partial.chapter.reference.id)
        assertEquals(page3, partial.position)
        // The curator has not read anything: the same work starts for them.
        assertTrue(context.service.work(context.bia, "toon", "42").next is NextReading.Start)

        context.service.complete(context.ana, id("c1"), 1)
        val next = context.service.work(context.ana, "toon", "42").next as NextReading.Continue
        assertEquals("c2", next.chapter.reference.id)
        assertNull(next.position)
        listOf("c2", "c3").forEach { context.service.mark(context.ana, id(it), true) }
        assertEquals(NextReading.UpToDate, context.service.work(context.ana, "toon", "42").next)
        assertEquals(listOf(context.ana to id("c1")), context.completions)
    }

    @Test
    fun `only reader actions record history while the work is in the personal library`() {
        val context = Context()
        val entry =
            context.library.add(
                snapshot(listOf(chapter("c3", "3"), chapter("c2", "2"), chapter("c2v2", "2v2"), chapter("c1", "1"))),
            )
        val library = context.database.bean<PersonalLibraryStore>()
        val history = context.database.bean<ReadingHistoryStore>()
        val user = context.ana
        val service = context.service
        val work = entry.libraryId

        service.savePosition(user, id("c3"), page3, 0)
        assertNull(history.entry(user, work))
        library.add(user, setOf(work))
        assertNull(history.entry(user, work))
        service.mark(user, id("c1"), true)
        service.markPreviousRead(user, id("c2"))
        assertNull(history.entry(user, work))

        service.savePosition(user, id("c3"), page5, 1)
        assertEquals(id("c3"), history.entry(user, work)?.chapter)
        assertEquals(page5, service.chapter(user, id("c3"))?.position)
        context.readAt = 200
        service.complete(user, id("c2v2"), 0)
        val read = checkNotNull(history.entry(user, work))
        assertEquals(id("c2v2"), read.chapter)
        assertEquals(200L, read.readAt)
        assertTrue(service.chapter(user, id("c2"))?.read == true)

        service.mark(user, id("c2v2"), false)
        service.markPreviousRead(user, id("c3"))
        service.mark(user, id("c3"), true)
        context.store.markRead(user, listOf(id("tracked")))
        assertEquals(read, history.entry(user, work))

        library.remove(user, work)
        service.mark(user, id("c1"), false)
        val revision = checkNotNull(service.chapter(user, id("c1"))).revision
        assertTrue(service.savePosition(user, id("c1"), page3, revision).changed)
        assertEquals(read, history.entry(user, work))
    }

    @Test
    fun `the history page shows current progress and falls back to saved chapter metadata`() {
        val context = Context()
        val user = context.ana
        val membership = context.database.bean<PersonalLibraryStore>()
        val first = context.library.add(snapshot())
        val second = context.library.add(snapshot(listOf(chapter("partial", "1", manga = "43")), manga = "43"))
        val third = context.library.add(snapshot(emptyList(), manga = "44"))
        membership.add(user, setOf(first.libraryId, second.libraryId, third.libraryId))
        context.service.complete(user, id("c1"), 0)
        context.service.savePosition(user, id("partial", manga = "43"), page5, 0)
        val missing = id("missing", manga = "44")
        context.store.save(
            user,
            missing,
            ProgressChange.Complete,
            0,
            HistoryRecord(third.libraryId, missing, "Archived chapter", "11", 300),
        )
        context.service.mark(user, missing, false)

        val history =
            ReadingHistoryService(
                context.database.bean(),
                context.library,
                context.database.bean(),
                context.store,
                context.service,
            )
        val entries = history.page(user, null, 10).entries.associateBy { it.libraryId }
        val read = entries.getValue(first.libraryId)
        assertEquals("Work", read.title)
        assertEquals("Chapter c1", read.chapterName)
        assertEquals(ReadingState.READ, read.state)
        assertTrue(read.readable)
        val partial = entries.getValue(second.libraryId)
        assertEquals(ReadingState.READING, partial.state)
        assertEquals(page5, partial.position)
        val unread = entries.getValue(third.libraryId)
        assertEquals("Archived chapter", unread.chapterName)
        assertEquals("11", unread.chapterNumber)
        assertEquals(ReadingState.UNREAD, unread.state)
        assertNull(unread.position)
        assertFalse(unread.readable)
    }

    @Test
    fun `the most recent readable partial continues before an earlier unread chapter`() {
        val context = Context()
        context.library.add(snapshot())
        context.service.savePosition(context.ana, id("c3"), page5, 0)
        val next = context.service.work(context.ana, "toon", "42").next as NextReading.Continue
        assertEquals("c3", next.chapter.reference.id)
        assertEquals(page5, next.position)
    }

    @Test
    fun `stale saves are refused after a newer save or a manual mark`() {
        val context = Context()
        val first = context.service.savePosition(context.ana, id("c1"), page3, 0)
        assertTrue(first.changed)
        assertEquals(1L, first.progress?.revision)
        // A late save from another tab, based on the same revision, loses.
        context.service.savePosition(context.ana, id("c1"), page5, 1)
        val late = context.service.savePosition(context.ana, id("c1"), page3, 1)
        assertTrue(late.conflict)
        assertEquals(page5, late.progress?.position)

        val unread = context.service.mark(context.ana, id("c1"), false)
        assertEquals(ReadingState.UNREAD, unread.progress?.state)
        assertNull(unread.progress?.position)
        val afterMark = context.service.savePosition(context.ana, id("c1"), page5, 2)
        assertTrue(afterMark.conflict)
        assertEquals(ReadingState.UNREAD, context.service.chapter(context.ana, id("c1"))?.state)
        assertTrue(context.service.complete(context.ana, id("c1"), 2).conflict)
        assertTrue(context.completions.isEmpty())

        // A new visit based on the current revision reads again.
        assertEquals(
            ReadingState.READING,
            context.service
                .savePosition(context.ana, id("c1"), page3, 3)
                .progress
                ?.state,
        )
    }

    @Test
    fun `a first source page only updates reading that has already started`() {
        val context = Context()
        val chapter = id("c1")
        val firstPage = ReadingPosition(0, 1, 0)
        val secondPart = ReadingPosition(0, 2, 1)
        val secondPage = ReadingPosition(1, 1, 2)
        val service = context.service
        val initial = service.savePosition(context.ana, chapter, firstPage, 0)
        val split = service.savePosition(context.ana, chapter, secondPart, 0)
        assertNull(initial.progress)
        assertNull(split.progress)

        val started = service.savePosition(context.ana, chapter, secondPage, 0)
        val returned = service.savePosition(context.ana, chapter, firstPage, 1)
        assertEquals(ReadingState.READING, started.progress?.state)
        assertEquals(firstPage, returned.progress?.position)

        val unread = context.service.mark(context.ana, chapter, false)
        val reopened = context.service.savePosition(context.ana, chapter, firstPage, 3)
        assertFalse(reopened.changed)
        assertEquals(unread.progress, reopened.progress)
    }

    @Test
    fun `OPDS records over the current progress by the reader's rules and completes with the key's automations`() {
        val context = Context()
        val service = context.service
        val chapter = id("c1")
        val none = OpdsCompletion(false, emptySet())
        assertNull(service.recordFromOpds(context.ana, chapter, ProgressChange.Position(ReadingPosition(0, 1, 0)), none).progress)
        // No revision: a web reader's save moved the revision, and the stream still applies.
        service.savePosition(context.ana, chapter, page3, 0)
        val moved = service.recordFromOpds(context.ana, chapter, ProgressChange.Position(page5), none)
        assertEquals(page5, moved.progress?.position)
        val back = service.recordFromOpds(context.ana, chapter, ProgressChange.Position(ReadingPosition(0, 1, 0)), none)
        assertEquals(ReadingPosition(0, 1, 0), back.progress?.position, "the last page asked wins, even going back")
        assertFalse(service.savePosition(context.ana, chapter, page3, 1).changed, "an older reader view gets a conflict")

        val chosen = OpdsCompletion(true, setOf("acc-1"))
        val done = service.recordFromOpds(context.ana, chapter, ProgressChange.Complete, chosen)
        assertEquals(ReadingState.READ, done.progress?.state)
        assertEquals(listOf(chapter to chosen), context.opdsCompletions.toList())
        assertTrue(context.completions.isEmpty(), "the reader's completion hook is not the OPDS one")
        assertFalse(
            service.recordFromOpds(context.ana, chapter, ProgressChange.Position(page3), none).changed,
            "a read chapter ignores positions",
        )
    }

    @Test
    fun `a position never turns a read chapter back to reading and a repeated completion is unchanged`() {
        val context = Context()
        context.service.complete(context.ana, id("c1"), 0)
        val saved = context.service.savePosition(context.ana, id("c1"), page3, 1)
        assertFalse(saved.conflict)
        assertFalse(saved.changed)
        assertEquals(ReadingState.READ, saved.progress?.state)
        assertFalse(context.service.complete(context.ana, id("c1"), 1).changed)
        assertEquals(1, context.completions.size)
        // Marking a never opened chapter unread records nothing.
        assertNull(context.service.mark(context.ana, id("c2"), false).progress)
    }

    @Test
    fun `concurrent saves based on one revision apply exactly once`() {
        val context = Context()
        context.service.savePosition(context.ana, id("c1"), page3, 0)
        val pool = Executors.newFixedThreadPool(4)
        val results =
            (1..8)
                .map { index ->
                    pool.submit<Boolean> {
                        context.service
                            .savePosition(
                                context.ana,
                                id("c1"),
                                ReadingPosition(index, 1, index),
                                1,
                            ).changed
                    }
                }.map { it.get(30, TimeUnit.SECONDS) }
        pool.shutdown()
        assertEquals(1, results.count { it })
        assertEquals(2L, context.service.chapter(context.ana, id("c1"))?.revision)
    }

    @Test
    fun `progress survives a restart and is removed with its user`() {
        val path = directory.resolve("restart.sqlite")
        val context = Context(path)
        context.service.savePosition(context.ana, id("c2"), page5, 0)
        context.service.complete(context.bia, id("c1"), 0)
        val reopened = Context(path, create = false)
        assertEquals(page5, reopened.service.chapter(context.ana, id("c2"))?.position)

        reopened.users.remove(context.bia) { _, _ -> }
        assertEquals(
            1,
            reopened.database.persistence.db
                .read { ChapterProgressTable.selectAll().count() },
        )
        assertEquals(
            AccountFailure.USER_NOT_FOUND,
            assertThrows<AccountFailure> { reopened.service.chapter(context.bia, id("c1")) }.code,
        )
    }

    @Test
    fun `library add, removal and detachment keep progress on the chapter identity`() {
        val context = Context()
        context.service.complete(context.ana, id("c1"), 0)
        val entry = context.library.add(snapshot())
        assertEquals(
            1,
            context.service
                .work(context.ana, "toon", "42")
                .chapters.size,
        )
        context.fixture().bind(entry.libraryId, null, null)
        // A detached work keeps its stored chapter list and the same progress.
        assertEquals("c2", (context.service.work(context.ana, "toon", "42").next as NextReading.Continue).chapter.reference.id)
        context.library.removeById(entry.libraryId)
        assertEquals(ReadingState.READ, context.service.chapter(context.ana, id("c1"))?.state)
        // Without any listing the history stays but no chapter is listed.
        assertTrue(
            context.service
                .work(context.ana, "toon", "42")
                .chapters
                .isEmpty(),
        )
    }

    @Test
    fun `a migration keeps read marks on the chapters of the same number and never a position`() {
        val context = Context()
        context.database.installFixtureSource("flix")
        // Read before the work was in the library: the progress has no chapter key yet.
        context.service.complete(context.ana, id("c1"), 0)
        val entry = context.library.add(snapshot())
        context.service.savePosition(context.ana, id("c2"), page3, 0)
        context.service.complete(context.bia, id("c2"), 0)

        val target =
            listOf(
                Chapter(SourceReference("flix", "extra", """{"id":"extra"}"""), "7", "Extra", null),
                chapter("f2v2", "2", "flix", "7"),
                chapter("f2", "2", "flix", "7"),
                chapter("f1", "1", "flix", "7"),
            )
        val manga = Manga(SourceReference("flix", "7", """{"id":"7"}"""), "Work")
        context.library.migrate(
            entry.libraryId,
            entry.bindingRevision,
            CatalogSnapshot(MangaDetails(manga, target, "fixture-a"), 200),
            "fixture-a",
        )

        fun state(
            user: String,
            chapterId: String,
        ) = context.service.chapter(user, id(chapterId, "flix", "7"))?.state
        assertEquals(ReadingState.READ, state(context.ana, "f1"))
        assertEquals(ReadingState.READ, state(context.bia, "f2v2"))
        // A partial position belongs to the version it was saved on; a chapter without a number to nobody.
        assertNull(state(context.ana, "f2v2"))
        assertNull(state(context.ana, "extra"))
        assertEquals(page3, context.service.chapter(context.ana, id("c2"))?.position)
        // Every listing of the work shows it, whichever variant of the number is shown.
        val chapters = context.service.work(context.bia, "flix", "7").chapters
        assertEquals(ReadingState.READ, chapters.single { it.chapter.chapterId.startsWith("f2") }.state)
    }

    @Test
    fun `chapters that cannot be read are never offered and downloads stay readable`() {
        val context = Context(installed = false)
        context.library.add(snapshot())
        assertEquals(NextReading.Unavailable, context.service.work(context.ana, "toon", "42").next)
        context.repositories.register(
            DownloadedOutputs.chapter("job-2", "library/manga-work-12345678/chapter-c-job-2.cbz", "c2", sourceId = "toon", mangaId = "42"),
        )
        assertEquals("c2", (context.service.work(context.ana, "toon", "42").next as NextReading.Start).chapter.reference.id)
    }

    @Test
    fun `invalid identities, positions and revisions are typed rule violations`() {
        val context = Context()
        assertEquals(
            ReadingProgressRuleViolation.INVALID_CHAPTER,
            assertThrows<ReadingProgressRuleViolation> { context.service.work(context.ana, " ", "42") }.code,
        )
        assertEquals(
            ReadingProgressRuleViolation.INVALID_POSITION,
            assertThrows<ReadingProgressRuleViolation> { ReadingPosition(1, 0, 0) }.code,
        )
        assertEquals(
            ReadingProgressRuleViolation.INVALID_REVISION,
            assertThrows<ReadingProgressRuleViolation> { context.service.savePosition(context.ana, id("c1"), page3, -1) }.code,
        )
    }

    @Test
    fun `status follows the account and the registered copy across chapter versions`() {
        val context = Context()
        val entry = context.library.add(snapshot())
        context.service.savePosition(context.ana, id("c1"), page3, 0)
        context.service.mark(context.ana, id("c2"), true)
        context.library.refreshSnapshot(
            entry.identity,
            entry.membershipRevision,
            snapshot(listOf(chapter("c3-v2", "3"), chapter("c3", "3"), chapter("c2-new", "2"), chapter("c1", "1")))
                .copy(obtainedAt = 200),
        )
        context.service.mark(context.ana, id("c3"), true)
        val current = checkNotNull(context.library.entry(entry.identity))
        for (origin in DownloadOrigin.entries) {
            val copy =
                DownloadedOutputs
                    .chapter(
                        "copy-$origin",
                        "library/manga-work-12345678/chapter-$origin.cbz",
                        "c2",
                        sourceId = "toon",
                        mangaId = "42",
                    ).copy(origin = origin, libraryId = current.libraryId, chapterKey = current.chapter("c2")?.key)
            context.repositories.register(copy)
            val ana = context.service.statuses(context.ana, emptySet(), listOf(current)).getValue(entry.identity)
            val bia = context.service.statuses(context.bia, emptySet(), listOf(current)).getValue(entry.identity)
            assertEquals(setOf(ChapterStatus.UNREAD, ChapterStatus.STARTED), ana.chapters[id("c1")])
            assertEquals(setOf(ChapterStatus.COMPLETED), ana.chapters[id("c3-v2")])
            assertEquals(setOf(ChapterStatus.COMPLETED, ChapterStatus.DOWNLOADED), ana.chapters[id("c2-new")])
            assertEquals(setOf(ChapterStatus.UNREAD, ChapterStatus.DOWNLOADED), bia.chapters[id("c2-new")])
            assertEquals(ChapterStatus.entries.toSet(), ana.work)
            assertEquals(setOf(ChapterStatus.UNREAD, ChapterStatus.DOWNLOADED), bia.work)
            context.repositories.discard(copy.id, "test")
        }
        val ana = context.service.statuses(context.ana, emptySet(), listOf(current)).getValue(entry.identity)
        assertEquals(setOf(ChapterStatus.COMPLETED), ana.chapters[id("c2-new")])
        assertNull(ana.chapters[id("unknown")])
    }

    @Test
    fun `a work read through OPDS stays read when its source lists another variant of a read chapter`() {
        val context = Context()
        val entry = context.library.add(snapshot())
        // OPDS serves downloaded chapters, and the downloaded variant stays the one shown.
        context.repositories.register(
            DownloadedOutputs
                .chapter("copy", "library/manga-work-12345678/chapter-copy.cbz", "c3", sourceId = "toon", mangaId = "42")
                .copy(libraryId = entry.libraryId, chapterKey = checkNotNull(context.library.entry(entry.identity)).chapter("c3")?.key),
        )
        listOf("c1", "c2", "c3").forEach {
            context.service.recordFromOpds(context.ana, id(it), ProgressChange.Complete, OpdsCompletion(false, emptySet()))
        }
        context.library.refreshSnapshot(
            entry.identity,
            entry.membershipRevision,
            snapshot(listOf(chapter("c3-v2", "3"), chapter("c3", "3"), chapter("c2", "2"), chapter("c1", "1"))).copy(obtainedAt = 200),
        )

        assertEquals(setOf(ChapterStatus.COMPLETED, ChapterStatus.DOWNLOADED), context.workStatus(context.ana, entry.libraryId))
        assertEquals(setOf(ChapterStatus.UNREAD, ChapterStatus.DOWNLOADED), context.workStatus(context.bia, entry.libraryId))
    }

    @Test
    fun `a download kept from a previous source never makes a read work unread`() {
        val context = Context()
        val entry = context.library.add(snapshot())
        listOf("c1", "c2", "c3").forEach { context.service.complete(context.ana, id(it), 0) }
        context.repositories.register(
            DownloadedOutputs
                .chapter("kept", "library/manga-work-12345678/chapter-kept.cbz", "f1", sourceId = "flix", mangaId = "7")
                .copy(libraryId = entry.libraryId, chapterKey = checkNotNull(context.library.entry(entry.identity)).chapter("c1")?.key),
        )

        assertEquals(
            setOf(ChapterStatus.COMPLETED, ChapterStatus.DOWNLOADED),
            context.workStatus(context.ana, entry.libraryId),
        )
    }

    /** The statuses the library filters use for the work, checked against the unread count its card shows. */
    private fun Context.workStatus(
        userId: String,
        libraryId: String,
    ): Set<ChapterStatus> {
        val statuses = service.statuses(userId, listOf(StatusLookup(null, libraryId, null))).single()
        val filtered = service.matchingLibraryIds(listOf(libraryId), StatusFilter(userId, setOf(ChapterStatus.UNREAD)))
        val unread = service.libraryReading(userId).getValue(libraryId).unread
        assertEquals(unread > 0, ChapterStatus.UNREAD in statuses)
        assertEquals(unread > 0, libraryId in filtered)
        return statuses
    }

    private fun Context.fixture() = database

    private fun PersistenceFixture.bind(
        libraryId: String,
        sourceId: String?,
        mangaId: String?,
    ) = persistence.db.write {
        val changed =
            ServerLibraryEntriesTable.update({ ServerLibraryEntriesTable.libraryId eq libraryId }) {
                it[ServerLibraryEntriesTable.sourceId] = sourceId
                it[ServerLibraryEntriesTable.mangaId] = mangaId
            }
        check(changed == 1)
    }
}
