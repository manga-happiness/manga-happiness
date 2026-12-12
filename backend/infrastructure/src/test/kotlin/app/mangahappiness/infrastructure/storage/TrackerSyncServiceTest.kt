package app.mangahappiness.infrastructure.storage

import app.mangahappiness.application.SourceRuntime
import app.mangahappiness.application.TrackerFailure
import app.mangahappiness.application.TrackerProvider
import app.mangahappiness.application.models.OpdsCompletion
import app.mangahappiness.application.models.RuntimeState
import app.mangahappiness.application.models.TrackerAccount
import app.mangahappiness.application.models.TrackerAuthKind
import app.mangahappiness.application.models.TrackerCredentials
import app.mangahappiness.application.models.TrackerProgress
import app.mangahappiness.application.models.TrackerSyncResult
import app.mangahappiness.application.models.TrackerWork
import app.mangahappiness.application.services.ReadingProgressService
import app.mangahappiness.application.services.SourceService
import app.mangahappiness.application.services.TrackerService
import app.mangahappiness.application.services.TrackerSyncService
import app.mangahappiness.application.stores.ReadingProgressStore
import app.mangahappiness.application.stores.TrackerConnectionStore
import app.mangahappiness.application.stores.TrackerLinkStore
import app.mangahappiness.application.stores.UserStore
import app.mangahappiness.domain.models.catalog.CatalogSnapshot
import app.mangahappiness.domain.models.catalog.Chapter
import app.mangahappiness.domain.models.catalog.Manga
import app.mangahappiness.domain.models.catalog.MangaDetails
import app.mangahappiness.domain.models.progress.ChapterIdentity
import app.mangahappiness.domain.models.progress.ProgressChange
import app.mangahappiness.domain.models.progress.ReadingState
import app.mangahappiness.domain.models.source.SourceDescriptor
import app.mangahappiness.domain.models.source.SourceReference
import app.mangahappiness.domain.models.tracker.TrackerEntry
import app.mangahappiness.domain.models.tracker.TrackerListStatus
import app.mangahappiness.domain.models.tracker.TrackerRuleViolation
import app.mangahappiness.domain.models.tracker.TrackerWorkKey
import app.mangahappiness.domain.models.user.User
import app.mangahappiness.domain.models.user.UserRole
import app.mangahappiness.domain.models.user.Username
import app.mangahappiness.infrastructure.storage.exposed.tables.TrackerLinksTable
import app.mangahappiness.infrastructure.storage.exposed.tables.TrackerOperationsTable
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir
import java.lang.reflect.Proxy
import java.net.URI
import java.nio.file.Path
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

@WithPersistence
class TrackerSyncServiceTest {
    @TempDir lateinit var directory: Path

    /**
     * A counter per account and remote work; accounts listed in [down] do not answer. A second fake
     * ([id]) may share the counters, outages and sends of the first.
     */
    private class FakeTracker(
        override val id: String = "myanimelist",
        val counters: ConcurrentHashMap<String, Int> = ConcurrentHashMap(),
        val down: MutableSet<String> = mutableSetOf(),
        val updates: MutableList<String> = mutableListOf(),
    ) : TrackerProvider {
        override val name = id
        override val authKind = TrackerAuthKind.OAUTH
        override val available = true
        var rateLimited = false

        private fun owner(credentials: TrackerCredentials) = credentials.accessToken.substringAfter(':')

        private fun answer(credentials: TrackerCredentials) {
            if (owner(credentials) in down) throw TrackerFailure(TrackerFailure.UNAVAILABLE, true)
            if (rateLimited) throw TrackerFailure(TrackerFailure.RATE_LIMITED, true, 7)
        }

        override fun authorizationUrl(
            state: String,
            verifier: String,
            redirectUri: String,
        ) = "https://tracker.invalid/authorize?state=$state"

        override fun exchange(
            code: String,
            verifier: String,
            redirectUri: String,
        ) = TrackerCredentials("token:${code.removePrefix("code-")}")

        override fun account(credentials: TrackerCredentials) = TrackerAccount(owner(credentials), owner(credentials))

        override fun search(
            credentials: TrackerCredentials,
            query: String,
        ) = emptyList<TrackerWork>()

        override fun progress(
            credentials: TrackerCredentials,
            remoteId: String,
        ): TrackerProgress? {
            answer(credentials)
            return counters["${owner(credentials)}/$remoteId"]?.let { TrackerProgress(it) }
        }

        override fun updateProgress(
            credentials: TrackerCredentials,
            remoteId: String,
            chaptersRead: Int,
        ): TrackerProgress {
            answer(credentials)
            counters["${owner(credentials)}/$remoteId"] = chaptersRead
            updates += "${owner(credentials)}/$remoteId=$chaptersRead"
            return TrackerProgress(chaptersRead)
        }

        override fun saveEntry(
            credentials: TrackerCredentials,
            remoteId: String,
            entry: TrackerEntry,
        ): TrackerEntry {
            answer(credentials)
            counters["${owner(credentials)}/$remoteId"] = entry.chaptersRead
            updates += "${owner(credentials)}/$remoteId:${entry.status.wire}=${entry.chaptersRead}"
            return entry
        }
    }

    private fun idleRuntime(): SourceRuntime =
        Proxy.newProxyInstance(SourceRuntime::class.java.classLoader, arrayOf(SourceRuntime::class.java)) { _, method, _ ->
            when (method.name) {
                "sources" -> listOf(SourceDescriptor("toon", "Toon", "pt-br", "1.0.0", emptyMap(), "fixture-a"))
                "state" -> RuntimeState(emptyList(), emptyList())
                else -> error("sync must not call the runtime (${method.name})")
            }
        } as SourceRuntime

    private inner class Context {
        val database = PersistenceFixture(directory.resolve("sync-${UUID.randomUUID()}.sqlite")).also { it.installFixtureSource("toon") }
        val repositories = BusinessRepositories(database)
        val library = libraryRepository(database)
        val sources =
            SourceService(
                idleRuntime(),
                repositories,
                MemoryTransientCatalog(),
                repositories,
                library = library,
                cacheSettings = repositories,
                installations = SourceRepositories(database),
            )
        val provider = FakeTracker()
        val other = FakeTracker("anilist", provider.counters, provider.down, provider.updates)
        val trackers = TrackerService(listOf(provider, other), database.bean<TrackerConnectionStore>(), MemoryTrackerAuthorizationStore())
        val progressStore = database.bean<ReadingProgressStore>()
        var clock = 1_000_000L
        val links = database.bean<TrackerLinkStore>()
        val progress: ReadingProgressService =
            ReadingProgressService(
                progressStore,
                library,
                sources,
                repositories,
                completed = { user, chapter -> sync.chapterCompleted(user, chapter) },
                marked = { user, chapter, read -> sync.chapterMarked(user, chapter, read) },
                completedFromOpds = { user, chapter, completion -> sync.chapterCompleted(user, chapter, completion.trackerConnections) },
            )
        val sync: TrackerSyncService =
            TrackerSyncService(trackers, links, progress, progressStore, library, now = { clock }, retryBaseMillis = 1000)

        val users = database.bean<UserStore>()
        val ana = user("ana")

        fun user(name: String): String {
            val user = User(UUID.randomUUID().toString(), Username.parse(name), UserRole.READER, false, 1, 1, 1)
            users.create(user, "hash")
            return user.id
        }

        fun connect(
            account: String,
            tracker: String = "myanimelist",
        ): String {
            val url = trackers.authorize(ana, "s".repeat(64), tracker, "http://localhost:8080")
            val state =
                URI(url)
                    .query
                    .split('&')
                    .first { it.startsWith("state=") }
                    .removePrefix("state=")
            return trackers.complete(ana, "s".repeat(64), tracker, "code-$account", state).id
        }

        fun chapter(number: Int) = ChapterIdentity("toon", "42", "c$number")

        fun read(vararg numbers: Int) = numbers.forEach { progress.mark(ana, chapter(it), true) }

        fun link(connection: String) =
            sync.link(ana, "toon", "42", connection, TrackerWork("77", "Remote work", url = "https://myanimelist.net/manga/77"))

        fun state(number: Int) = progress.chapter(ana, chapter(number))?.state
    }

    private fun snapshot(count: Int = 20): CatalogSnapshot {
        val chapters =
            (count downTo 1).map {
                Chapter(
                    SourceReference("toon", "c$it", """{"id":"c$it"}"""),
                    "42",
                    "Chapter $it",
                    it.toString(),
                )
            }
        return CatalogSnapshot(MangaDetails(Manga(SourceReference("toon", "42", """{"id":"42"}"""), "Work"), chapters, "fixture-a"), 100)
    }

    @Test
    fun `links are explicit, replaceable and private, and follow the work into and out of the library`() {
        val context = Context()
        val connection = context.connect("acc-1")
        assertTrue(context.sync.links(context.ana, "toon", "42").isEmpty())
        val first = context.link(connection)
        assertEquals(TrackerWorkKey.Source("toon", "42"), first.link.work)
        assertEquals(
            "Remote work",
            context.sync
                .links(context.ana, "toon", "42")
                .single()
                .link.remoteTitle,
        )

        val entry = context.library.add(snapshot())
        assertEquals(
            TrackerWorkKey.Library(entry.libraryId),
            context.sync
                .links(context.ana, "toon", "42")
                .single()
                .link.work,
        )
        val replaced = context.sync.link(context.ana, "toon", "42", connection, TrackerWork("78", "Other work"))
        assertEquals(first.link.revision + 1, replaced.link.revision)
        assertEquals(1, context.sync.links(context.ana, "toon", "42").size)

        context.library.removeById(entry.libraryId)
        assertEquals(
            TrackerWorkKey.Source("toon", "42"),
            context.sync
                .links(context.ana, "toon", "42")
                .single()
                .link.work,
        )
        context.sync.unlink(context.ana, "toon", "42", connection)
        assertTrue(context.sync.links(context.ana, "toon", "42").isEmpty())
        assertEquals(
            TrackerRuleViolation.LINK_NOT_FOUND,
            assertThrows<TrackerRuleViolation> { context.sync.unlink(context.ana, "toon", "42", connection) }.code,
        )
        // Another user's connection is not reachable.
        val bia = context.user("bia")
        assertThrows<TrackerRuleViolation> { context.sync.link(bia, "toon", "42", connection, TrackerWork("1", "x")) }
    }

    @Test
    fun `a link of a library work survives a migration to another source`() {
        val context = Context()
        context.database.installFixtureSource("other")
        val entry = context.library.add(snapshot())
        val connection = context.connect("acc-1")
        val linked = context.link(connection)
        val target =
            CatalogSnapshot(MangaDetails(Manga(SourceReference("other", "99", """{"id":"99"}"""), "Work"), emptyList(), "fixture-a"), 100)
        context.library.migrate(entry.libraryId, entry.bindingRevision, target, "fixture-a")
        val after =
            context.sync
                .links(context.ana, "other", "99")
                .single()
                .link
        assertEquals(linked.link.id, after.id)
        assertEquals(TrackerWorkKey.Library(entry.libraryId), after.work)
        assertEquals("77", after.remoteId)
    }

    @Test
    fun `completing a linked chapter queues one send that is delivered later and never lowers the counter`() {
        val context = Context()
        context.library.add(snapshot())
        val connection = context.connect("acc-1")
        context.link(connection)
        context.read(1, 2)
        context.progress.complete(context.ana, context.chapter(3), 0)
        context.progress.complete(context.ana, context.chapter(4), 0)
        assertEquals(1L, context.database.operationCount(), "repeated sends coalesce")
        assertTrue(context.provider.updates.isEmpty(), "the reader request never calls the provider")
        context.sync.tick()
        assertEquals(listOf("acc-1/77=4"), context.provider.updates)
        assertEquals(
            4,
            context.sync
                .links(context.ana, "toon", "42")
                .single()
                .link.remoteProgress,
        )

        // The remote counter went ahead elsewhere: a later send does not lower it.
        context.provider.counters["acc-1/77"] = 10
        context.progress.complete(context.ana, context.chapter(5), 0)
        context.sync.tick()
        assertEquals(10, context.provider.counters["acc-1/77"])
        assertEquals(0L, context.database.operationCount())
    }

    @Test
    fun `a queued send is dropped when its trigger is disabled or its link replaced, and retried when the service fails`() {
        val context = Context()
        context.library.add(snapshot())
        val connection = context.connect("acc-1")
        context.link(connection)
        context.progress.complete(context.ana, context.chapter(1), 0)
        context.trackers.updateTriggers(context.ana, connection, sendOnRead = false, syncOnOpen = false)
        context.sync.tick()
        assertTrue(context.provider.updates.isEmpty())

        context.trackers.updateTriggers(context.ana, connection, sendOnRead = true, syncOnOpen = false)
        context.progress.complete(context.ana, context.chapter(2), 0)
        context.link(connection)
        context.sync.tick()
        assertTrue(context.provider.updates.isEmpty(), "replacing the link invalidated the queued send")

        context.progress.complete(context.ana, context.chapter(3), 0)
        context.provider.rateLimited = true
        context.sync.tick()
        val operation =
            context.database.persistence.db
                .read { TrackerOperationsTable.selectAll().single() }
        assertEquals(1, operation[TrackerOperationsTable.attempts])
        assertEquals(context.clock + 7_000, operation[TrackerOperationsTable.nextAttemptAt], "the provider's wait is honoured")
        context.provider.rateLimited = false
        context.sync.tick()
        assertTrue(context.provider.updates.isEmpty(), "not due yet")
        context.clock += 7_000
        context.sync.tick()
        assertEquals(listOf("acc-1/77=3"), context.provider.updates)

        // A service that keeps failing gives up after the bounded attempts and records the error.
        context.provider.down += "acc-1"
        context.progress.complete(context.ana, context.chapter(4), 0)
        repeat(6) {
            context.sync.tick()
            context.clock += 60_000
        }
        assertEquals(0L, context.database.operationCount())
        assertEquals(
            TrackerFailure.UNAVAILABLE,
            context.sync
                .links(context.ana, "toon", "42")
                .single()
                .link.lastError,
        )
    }

    @Test
    fun `opening a library work synchronizes both ways, connection by connection`() {
        val context = Context()
        context.library.add(snapshot())
        val behind = context.connect("acc-1")
        val ahead = context.connect("acc-2", tracker = "anilist")
        listOf(behind, ahead).forEach {
            context.link(it)
            context.trackers.updateTriggers(context.ana, it, sendOnRead = false, syncOnOpen = true)
        }
        context.read(*(1..12).toList().toIntArray())
        context.provider.counters["acc-1/77"] = 5
        context.provider.counters["acc-2/77"] = 15
        context.progress.mark(context.ana, context.chapter(8), false)

        val results = context.sync.synchronize(context.ana, "toon", "42").associateBy { it.connectionId }
        // acc-1 is behind the leading run (1..7, chapter 8 was unmarked): raised to 7.
        assertEquals(TrackerSyncResult.SENT, results.getValue(behind).outcome)
        assertEquals(7, context.provider.counters["acc-1/77"])
        // acc-2 is ahead: 8 (manually unmarked) and 13..15 become read; nothing lowered remotely.
        assertEquals(TrackerSyncResult.IMPORTED, results.getValue(ahead).outcome)
        assertEquals(4, results.getValue(ahead).markedRead)
        assertEquals(ReadingState.READ, context.state(8))
        assertEquals(ReadingState.READ, context.state(15))
        assertNull(context.state(16))
        assertEquals(15, context.provider.counters["acc-2/77"])

        // One connection down never stops the other.
        context.provider.down += "acc-2"
        context.read(16, 17)
        val again = context.sync.synchronize(context.ana, "toon", "42").associateBy { it.connectionId }
        assertEquals(TrackerSyncResult.FAILED, again.getValue(ahead).outcome)
        assertEquals(TrackerFailure.UNAVAILABLE, again.getValue(ahead).error)
        assertEquals(TrackerSyncResult.SENT, again.getValue(behind).outcome)
        assertEquals(17, context.provider.counters["acc-1/77"])
        assertEquals(ReadingState.READ, context.state(17), "local progress stays")
    }

    @Test
    fun `synchronizing needs the work in the library, and disconnecting removes links and sends`() {
        val context = Context()
        val connection = context.connect("acc-1")
        context.link(connection)
        context.trackers.updateTriggers(context.ana, connection, sendOnRead = true, syncOnOpen = true)
        assertEquals(
            TrackerRuleViolation.NOT_IN_LIBRARY,
            assertThrows<TrackerRuleViolation> { context.sync.synchronize(context.ana, "toon", "42") }.code,
        )
        context.library.add(snapshot())
        context.progress.complete(context.ana, context.chapter(1), 0)
        assertEquals(1L, context.database.operationCount())
        context.trackers.disconnect(context.ana, connection)
        assertEquals(
            0L,
            context.database.persistence.db
                .read { TrackerLinksTable.selectAll().count() },
        )
        assertEquals(0L, context.database.operationCount())
        assertEquals(ReadingState.READ, context.state(1), "local progress is kept")
        assertFalse(context.provider.updates.isNotEmpty())
    }

    @Test
    fun `a manual edit may lower the counter and drops a send still waiting`() {
        val context = Context()
        context.library.add(snapshot())
        val connection = context.connect("acc-1")
        context.link(connection)
        context.progress.complete(context.ana, context.chapter(1), 0)
        context.progress.complete(context.ana, context.chapter(2), 0)
        assertEquals(1L, context.database.operationCount())

        val saved =
            context.sync.saveEntry(context.ana, "toon", "42", connection, TrackerEntry(TrackerListStatus.ON_HOLD, 1, score = 7))
        assertEquals(TrackerListStatus.ON_HOLD, saved.status)
        assertEquals(0L, context.database.operationCount(), "the queued send would undo the edit")
        context.sync.tick()
        assertEquals(listOf("acc-1/77:on_hold=1"), context.provider.updates)
        assertEquals(
            1,
            context.sync
                .links(context.ana, "toon", "42")
                .single()
                .link.remoteProgress,
        )
        assertEquals(1, context.sync.entry(context.ana, "toon", "42", connection)?.chaptersRead)

        context.sync.unlink(context.ana, "toon", "42", connection)
        assertEquals(
            TrackerRuleViolation.LINK_NOT_FOUND,
            assertThrows<TrackerRuleViolation> { context.sync.entry(context.ana, "toon", "42", connection) }.code,
        )
    }

    @Test
    fun `manual marks always send, and an unread mark lowers only the counter whose last chapter it is`() {
        val context = Context()
        context.library.add(snapshot())
        val connection = context.connect("acc-1")
        context.link(connection)
        context.trackers.updateTriggers(context.ana, connection, sendOnRead = false, syncOnOpen = false)
        context.read(1, 2, 3, 4, 5, 6)
        context.sync.tick()
        assertEquals(listOf("acc-1/77=6"), context.provider.updates, "a manual read mark sends even without send after reading")

        // A counter beyond the unread chapter stays: chapter 3 is not its last chapter.
        context.progress.mark(context.ana, context.chapter(3), false)
        context.sync.tick()
        assertEquals(6, context.provider.counters["acc-1/77"])
        assertEquals(0L, context.database.operationCount())

        // The counter's own last chapter lowers it by one, and consecutive unread marks continue down;
        // a mark that could no longer apply once they are delivered is ignored.
        context.progress.mark(context.ana, context.chapter(6), false)
        context.progress.mark(context.ana, context.chapter(5), false)
        context.progress.mark(context.ana, context.chapter(2), false)
        assertEquals(1L, context.database.operationCount())
        context.sync.tick()
        assertEquals("acc-1/77=4", context.provider.updates.last())
        assertEquals(4, context.provider.counters["acc-1/77"])

        // The latest manual intent wins over a queued send of the other kind.
        context.read(2, 3, 5)
        context.progress.mark(context.ana, context.chapter(5), false)
        context.sync.tick()
        assertEquals(4, context.provider.counters["acc-1/77"])
        assertEquals(0L, context.database.operationCount())

        // A counter changed elsewhere since the mark is left alone.
        context.progress.mark(context.ana, context.chapter(4), false)
        context.provider.counters["acc-1/77"] = 9
        context.sync.tick()
        assertEquals(9, context.provider.counters["acc-1/77"])

        // Reading the entry right after a mark delivers the waiting send first, so it shows the mark.
        context.provider.counters["acc-1/77"] = 4
        context.read(4, 5)
        assertEquals(1L, context.database.operationCount())
        assertEquals(5, context.sync.entry(context.ana, "toon", "42", connection)?.chaptersRead)
        assertEquals(0L, context.database.operationCount())

        // A completion in the reader still follows "send after reading".
        context.provider.counters["acc-1/77"] = 3
        context.progress.complete(context.ana, context.chapter(7), 0)
        context.sync.tick()
        assertEquals(3, context.provider.counters["acc-1/77"])
        assertEquals(0L, context.database.operationCount())
    }

    @Test
    fun `an OPDS completion sends only to the connections the key chose that send after reading`() {
        val context = Context()
        context.library.add(snapshot())
        val first = context.connect("acc-1")
        val second = context.connect("acc-2", tracker = "anilist")
        context.link(first)
        context.link(second)
        // Manual marks send to every linked connection.
        context.read(1, 2)
        context.sync.tick()
        assertEquals(2, context.provider.counters["acc-2/77"])
        context.progress.recordFromOpds(context.ana, context.chapter(3), ProgressChange.Complete, OpdsCompletion(false, setOf(first)))
        context.sync.tick()
        assertEquals(3, context.provider.counters["acc-1/77"])
        assertEquals(2, context.provider.counters["acc-2/77"], "a connection the key did not choose receives nothing")

        // A chosen connection whose own send after reading is off receives nothing either.
        context.trackers.updateTriggers(context.ana, first, sendOnRead = false, syncOnOpen = false)
        context.progress.recordFromOpds(context.ana, context.chapter(4), ProgressChange.Complete, OpdsCompletion(false, setOf(first)))
        context.sync.tick()
        assertEquals(3, context.provider.counters["acc-1/77"])
        assertEquals(ReadingState.READ, context.state(4))
    }

    @Test
    fun `a counter saved by hand applies to the local marks and the other connections`() {
        val context = Context()
        context.library.add(snapshot())
        val first = context.connect("acc-1")
        val second = context.connect("acc-2", tracker = "anilist")
        context.link(first)
        context.link(second)
        context.trackers.updateTriggers(context.ana, second, sendOnRead = false, syncOnOpen = false)
        context.read(1, 2, 3, 4, 5, 6)
        context.sync.tick()
        assertEquals(6, context.provider.counters["acc-2/77"])

        context.sync.saveEntry(context.ana, "toon", "42", first, TrackerEntry(TrackerListStatus.READING, 4))
        assertEquals(ReadingState.READ, context.state(4))
        assertEquals(ReadingState.UNREAD, context.state(5), "lowered by hand, the chapters after it are unread")
        assertEquals(ReadingState.UNREAD, context.state(6))
        context.sync.tick()
        assertEquals(4, context.provider.counters["acc-1/77"])
        assertEquals(4, context.provider.counters["acc-2/77"], "the other connection follows the manual change whatever its triggers")

        context.sync.saveEntry(context.ana, "toon", "42", first, TrackerEntry(TrackerListStatus.READING, 8))
        assertEquals(ReadingState.READ, context.state(8), "raised by hand, the chapters up to it are read")
        assertNull(context.state(9))
        context.sync.tick()
        assertEquals(8, context.provider.counters["acc-2/77"])
    }

    @Test
    fun `the local counter offered by the dialog is the leading run of read chapters`() {
        val context = Context()
        context.library.add(snapshot())
        assertEquals(0, context.sync.localChapters(context.ana, "toon", "42"))
        context.read(1, 2, 3, 5)
        assertEquals(3, context.sync.localChapters(context.ana, "toon", "42"), "a gap stops the run")
    }

    @Test
    fun `linking a library work that synchronizes on open imports the remote progress right away`() {
        val context = Context()
        context.library.add(snapshot())
        val connection = context.connect("acc-1")
        context.trackers.updateTriggers(context.ana, connection, sendOnRead = true, syncOnOpen = true)
        context.provider.counters["acc-1/77"] = 3
        val linked = context.link(connection)
        assertEquals(3, linked.link.remoteProgress)
        assertEquals(ReadingState.READ, context.state(3))
        assertNull(context.state(4))
        assertTrue(context.provider.updates.isEmpty())
    }

    private fun PersistenceFixture.operationCount(): Long = persistence.db.read { TrackerOperationsTable.selectAll().count() }
}
