package app.mangahappiness.infrastructure.storage

import app.mangahappiness.application.SourceFailure
import app.mangahappiness.domain.models.catalog.CatalogCacheSettings
import app.mangahappiness.domain.models.catalog.CatalogContext
import app.mangahappiness.domain.models.catalog.CatalogPart
import app.mangahappiness.domain.models.catalog.CatalogSearch
import app.mangahappiness.domain.models.catalog.CatalogSnapshot
import app.mangahappiness.domain.models.catalog.Manga
import app.mangahappiness.domain.models.catalog.MangaDetails
import app.mangahappiness.domain.models.catalog.MangaIdentity
import app.mangahappiness.domain.models.catalog.MangaPage
import app.mangahappiness.domain.models.source.SourceReference
import app.mangahappiness.domain.models.source.session.SourceSession
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit

@Timeout(10)
class MemoryTransientCatalogTest {
    private val context = CatalogContext("source", emptyMap(), emptyList())
    private val identity = MangaIdentity("source", "manga")
    private val manga = Manga(SourceReference("source", "manga", "{}"), "Title")
    private val page = MangaPage(listOf(manga), 1, false)
    private val snapshot = CatalogSnapshot(MangaDetails(manga, emptyList()), 0)

    private fun search(query: String = "query") = CatalogSearch(context, query, 1, emptyMap())

    @Test
    fun `independent ttl reads never renew and references die with owner`() {
        var now = 0L
        val cache = MemoryTransientCatalog({ now })
        cache.configure(CatalogCacheSettings(1, 2))
        var calls = 0

        fun read() =
            cache.search(search()) {
                calls++
                page
            }
        read()
        cache.details(context, identity) { snapshot }
        now = 59_999
        read()
        assertEquals(1, calls)
        now = 60_000
        read()
        assertEquals(2, calls)
        assertNotNull(cache.snapshot(context, identity))
        now = 120_000
        assertNull(cache.snapshot(context, identity))
        assertNull(cache.manga(context, identity))
    }

    @Test
    fun `lru and weight limits discard owned references without orphan indices`() {
        val cache = MemoryTransientCatalog(maxEntries = 2)
        cache.search(search("first")) { page }
        cache.search(search("second")) { page.copy(items = emptyList()) }
        cache.search(search("first")) { error("cached") }
        cache.search(search("third")) { page.copy(items = emptyList()) }
        cache.search(search("fourth")) { page.copy(items = emptyList()) }
        assertNull(cache.manga(context, identity))
        val bounded = MemoryTransientCatalog(maxBytes = 10)
        assertEquals("CATALOG_CAPACITY", assertThrows(SourceFailure::class.java) { bounded.search(search()) { page } }.code)
        assertNull(bounded.manga(context, identity))
        assertEquals(
            "CATALOG_CAPACITY",
            assertThrows(SourceFailure::class.java) {
                cache.search(search("x".repeat(33_000))) { error("must reject before runtime") }
            }.code,
        )
    }

    @Test
    fun `canonical filters and context isolate source page preferences and sessions`() {
        val cache = MemoryTransientCatalog()
        val first = search().copy(filters = linkedMapOf("a" to listOf(1, true), "b" to mapOf("y" to 2, "x" to 1)))
        cache.search(first) { page }
        cache.search(first.copy(filters = linkedMapOf("b" to mapOf("x" to 1, "y" to 2), "a" to listOf(1, true)))) { error("equivalent") }
        var calls = 0
        for (key in listOf(
            first.copy(page = 2),
            first.copy(query = "other"),
            first.copy(filters = mapOf("a" to 2)),
            first.copy(context = context.copy(sourceId = "other")),
            first.copy(context = context.copy(preferences = mapOf("title" to true))),
            first.copy(context = context.copy(sessions = listOf(SourceSession("id", "source", 2, 3, "ACTIVE")))),
        )) {
            cache.search(key) {
                calls++
                page
            }
        }
        assertEquals(6, calls)
        cache.invalidateSource("source")
        assertNull(cache.manga(context, identity))
    }

    @Test
    fun `selections survive session revisions and statuses but not a new identity`() {
        val cache = MemoryTransientCatalog()
        val reading = context.copy(sessions = listOf(SourceSession("session", "source", 1, 1, "ACTIVE")))
        cache.search(search().copy(context = reading)) { page }

        // Reading online updates cookies and status inside the same session generation.
        val updated = reading.copy(sessions = listOf(SourceSession("session", "source", 1, 7, "CHALLENGED")))
        assertEquals(manga, cache.manga(updated, identity))

        // A new generation or another session is a new identity: the old selection does not apply.
        assertNull(cache.manga(reading.copy(sessions = listOf(SourceSession("session", "source", 2, 1, "ACTIVE"))), identity))
        assertNull(cache.manga(reading.copy(sessions = listOf(SourceSession("other", "source", 1, 1, "ACTIVE"))), identity))
    }

    @Test
    fun `results are kept under the sessions known once they loaded`() {
        val cache = MemoryTransientCatalog({ 0 })
        val opened = context.copy(sessions = listOf(SourceSession("session", "source", 1, 1, "UNVALIDATED")))

        // The context read before the first operation does not know the session it opens.
        cache.search(search(), settledSessions = { opened.sessions }) { page }
        cache.details(context, identity, settledSessions = { opened.sessions }) { snapshot }
        assertEquals(manga, cache.manga(opened, identity))
        assertEquals(snapshot, cache.snapshot(opened, identity))
        assertEquals(page, cache.search(search().copy(context = opened)) { error("kept under the settled session") })
        assertNull(cache.manga(context, identity))
        assertNull(cache.snapshot(context, identity))
    }

    @Test
    fun `forced refresh wins over older work and equivalent pending requests share failure or result`() {
        val cache = MemoryTransientCatalog()
        val started = CountDownLatch(1)
        val finish = CountDownLatch(1)
        Executors.newFixedThreadPool(2).use { executor ->
            val old =
                executor.submit<MangaPage> {
                    cache.search(search()) {
                        started.countDown()
                        check(finish.await(3, TimeUnit.SECONDS))
                        page
                    }
                }
            check(started.await(3, TimeUnit.SECONDS))
            val fresh = page.copy(items = listOf(manga.copy(title = "Fresh")))
            assertEquals(fresh, cache.search(search(), true) { fresh })
            finish.countDown()
            assertEquals("CATALOG_SUPERSEDED", (assertThrows(ExecutionException::class.java) { old.get() }.cause as SourceFailure).code)
            assertEquals(fresh, cache.search(search()) { error("cached") })
        }
        assertThrows(SourceFailure::class.java) { cache.search(search(), true) { throw SourceFailure("BLOCKED") } }
        var calls = 0
        cache.search(search()) {
            calls++
            page
        }
        assertEquals(1, calls)
    }

    @Test
    fun `cancelling a catalog caller releases its wait and lets other callers reload`() {
        val cache = MemoryTransientCatalog()
        val loading = CountDownLatch(1)
        val finish = CountDownLatch(1)
        val owner =
            FutureTask {
                cache.search(search()) {
                    loading.countDown()
                    try {
                        check(finish.await(5, TimeUnit.SECONDS))
                    } catch (_: InterruptedException) {
                        Thread.currentThread().interrupt()
                        throw SourceFailure("CANCELLED")
                    }
                    page
                }
            }
        val cancelled = FutureTask { cache.search(search()) { error("cancelled waiter must not load") } }
        val remaining = FutureTask { cache.search(search()) { page } }
        val ownerThread = Thread.ofVirtual().start(owner)
        try {
            check(loading.await(2, TimeUnit.SECONDS))
            val cancelledThread = Thread.ofVirtual().start(cancelled)
            val remainingThread = Thread.ofVirtual().start(remaining)
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2)
            while (cancelledThread.state != Thread.State.WAITING || remainingThread.state != Thread.State.WAITING) {
                check(System.nanoTime() < deadline)
                Thread.sleep(5)
            }
            cancelledThread.interrupt()
            assertEquals(
                "CANCELLED",
                (assertThrows(ExecutionException::class.java) { cancelled.get(2, TimeUnit.SECONDS) }.cause as SourceFailure).code,
            )

            ownerThread.interrupt()
            assertEquals(
                "CANCELLED",
                (assertThrows(ExecutionException::class.java) { owner.get(2, TimeUnit.SECONDS) }.cause as SourceFailure).code,
            )
            assertEquals(page, remaining.get(2, TimeUnit.SECONDS))
        } finally {
            finish.countDown()
        }
    }

    @Test
    fun `different partial refreshes cannot share a pending operation or publish older results`() {
        val cache = MemoryTransientCatalog({ 0 })
        val started = CountDownLatch(1)
        val finish = CountDownLatch(1)
        Executors.newSingleThreadExecutor().use { executor ->
            val old =
                executor.submit<CatalogSnapshot> {
                    cache.details(context, identity, true, part = CatalogPart.DETAILS) {
                        started.countDown()
                        check(finish.await(3, TimeUnit.SECONDS))
                        snapshot
                    }
                }
            check(started.await(3, TimeUnit.SECONDS))
            val refreshed = snapshot.copy(details = snapshot.details.copy(manga = manga.copy(title = "Current")))
            assertEquals(refreshed, cache.details(context, identity, true, part = CatalogPart.CHAPTERS) { refreshed })
            finish.countDown()
            assertEquals("CATALOG_SUPERSEDED", (assertThrows(ExecutionException::class.java) { old.get() }.cause as SourceFailure).code)
            assertEquals(refreshed, cache.snapshot(context, identity))
        }
    }

    @Test
    fun `compatible pending readers share one failing operation`() {
        val cache = MemoryTransientCatalog()
        val started = CountDownLatch(1)
        val finish = CountDownLatch(1)
        val ready = CountDownLatch(1)
        val waiter =
            java.util.concurrent.atomic
                .AtomicReference<Thread>()
        Executors.newFixedThreadPool(2).use { executor ->
            val owner =
                executor.submit<MangaPage> {
                    cache.search(search()) {
                        started.countDown()
                        check(finish.await(3, TimeUnit.SECONDS))
                        throw SourceFailure("BLOCKED")
                    }
                }
            check(started.await(3, TimeUnit.SECONDS))
            val shared =
                executor.submit<MangaPage> {
                    waiter.set(Thread.currentThread())
                    ready.countDown()
                    cache.search(search()) { error("must share operation") }
                }
            check(ready.await(3, TimeUnit.SECONDS))
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3)
            while (waiter.get().state != Thread.State.WAITING) {
                check(System.nanoTime() < deadline)
                Thread.yield()
            }
            finish.countDown()
            for (future in listOf(owner, shared)) {
                assertEquals("BLOCKED", (assertThrows(ExecutionException::class.java) { future.get() }.cause as SourceFailure).code)
            }
        }
    }

    @Test
    fun `pending budget remains occupied after invalidation until operation exits`() {
        val cache = MemoryTransientCatalog(maxPending = 1)
        val started = CountDownLatch(1)
        val finish = CountDownLatch(1)
        Executors.newSingleThreadExecutor().use { executor ->
            val work =
                executor.submit<MangaPage> {
                    cache.search(search()) {
                        started.countDown()
                        check(finish.await(3, TimeUnit.SECONDS))
                        page
                    }
                }
            check(started.await(3, TimeUnit.SECONDS))
            cache.configure(CatalogCacheSettings(10, 30))
            assertEquals("CATALOG_CAPACITY", assertThrows(SourceFailure::class.java) { cache.search(search()) { page } }.code)
            finish.countDown()
            assertEquals("CATALOG_SUPERSEDED", (assertThrows(ExecutionException::class.java) { work.get() }.cause as SourceFailure).code)
            cache.search(search()) { page }
        }
    }

    @Test
    fun `ttl configuration invalidates only changed category and does not load automatically`() {
        val cache = MemoryTransientCatalog()
        cache.search(search()) { page }
        cache.details(context, identity) { snapshot }
        cache.configure(CatalogCacheSettings(30, 45))
        assertNull(cache.snapshot(context, identity))
        assertEquals(page, cache.search(search()) { error("search category unaffected") })
    }
}
