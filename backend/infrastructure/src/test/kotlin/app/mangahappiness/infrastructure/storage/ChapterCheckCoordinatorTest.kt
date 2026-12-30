package app.mangahappiness.infrastructure.storage

import app.mangahappiness.application.AutomationFailure
import app.mangahappiness.application.SourceFailure
import app.mangahappiness.application.SourceRuntime
import app.mangahappiness.application.WorkLog
import app.mangahappiness.application.models.PendingUpdateError
import app.mangahappiness.application.models.RuntimeState
import app.mangahappiness.application.models.SourceWork
import app.mangahappiness.application.models.SourceWorkState
import app.mangahappiness.application.services.ChapterCheckCoordinator
import app.mangahappiness.application.services.SourceService
import app.mangahappiness.application.stores.CategoryStore
import app.mangahappiness.application.stores.ChapterCheckStore
import app.mangahappiness.application.stores.LibraryUpdateErrorStore
import app.mangahappiness.application.stores.PersonalLibraryStore
import app.mangahappiness.application.stores.ReadingProgressStore
import app.mangahappiness.application.stores.UserStore
import app.mangahappiness.domain.models.catalog.CatalogSnapshot
import app.mangahappiness.domain.models.catalog.Chapter
import app.mangahappiness.domain.models.catalog.Manga
import app.mangahappiness.domain.models.catalog.MangaDetails
import app.mangahappiness.domain.models.library.CategoryRule
import app.mangahappiness.domain.models.library.CategoryUse
import app.mangahappiness.domain.models.library.ChapterCheckItem
import app.mangahappiness.domain.models.library.ChapterCheckRun
import app.mangahappiness.domain.models.library.ChapterCheckSettings
import app.mangahappiness.domain.models.library.ChapterDiscovery
import app.mangahappiness.domain.models.library.CheckIntervalMode
import app.mangahappiness.domain.models.library.CheckOutcome
import app.mangahappiness.domain.models.library.CheckRunScope
import app.mangahappiness.domain.models.library.CheckRunState
import app.mangahappiness.domain.models.library.DiscoveryOrigin
import app.mangahappiness.domain.models.progress.ChapterIdentity
import app.mangahappiness.domain.models.source.SourceDescriptor
import app.mangahappiness.domain.models.source.SourceReference
import app.mangahappiness.domain.models.user.User
import app.mangahappiness.domain.models.user.UserRole
import app.mangahappiness.domain.models.user.Username
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir
import java.lang.reflect.Proxy
import java.nio.file.Path
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.time.ZonedDateTime
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@WithPersistence
class ChapterCheckCoordinatorTest {
    @TempDir lateinit var directory: Path

    /** 2027-01-15 08:00 UTC. */
    private var time = ZonedDateTime.of(2027, 1, 15, 8, 0, 0, 0, ZoneOffset.UTC).toInstant().toEpochMilli()
    private val hour = 3_600_000L
    private val day = 24 * hour

    /** Chapters each work lists right now, by manga ID, newest first. */
    private val listed = mutableMapOf<String, List<Chapter>>()

    /** Works whose next refresh waits for a person to solve a verification. */
    private val challenged = mutableSetOf<String>()

    private val refusing = mutableSetOf<String>()

    /** Failures the next refresh of a work ends with. */
    private val failing = mutableMapOf<String, SourceFailure>()

    /** What happens while the source answers the refresh of a work. */
    private var during: (String) -> Unit = {}
    private val refreshed = CopyOnWriteArrayList<String>()

    @Volatile private var gate: CountDownLatch? = null

    /** Settings that leave the reading options off, so works nobody follows are checked. */
    private val unfollowed = ChapterCheckSettings(skipUnread = false, skipNotStarted = false)

    private fun today(): LocalDate = LocalDate.ofInstant(Instant.ofEpochMilli(time), ZoneOffset.UTC)

    private fun chapter(
        manga: String,
        number: Int,
        released: Long? = null,
    ) = Chapter(
        SourceReference("toon", "$manga-$number", """{"id":"$manga-$number"}"""),
        manga,
        "Capítulo $number",
        "$number",
        released?.let { Instant.ofEpochMilli(it).toString() },
    )

    private fun manga(
        id: String,
        status: String? = null,
    ) = Manga(SourceReference("toon", id, """{"id":"$id"}"""), "Obra $id", status = status)

    private val runtime =
        Proxy.newProxyInstance(SourceRuntime::class.java.classLoader, arrayOf(SourceRuntime::class.java)) { _, method, args ->
            when (method.name) {
                "sources" -> {
                    listOf(SourceDescriptor("toon", "Toon", "pt-br", "1.0.0", emptyMap(), "fixture-a"))
                }

                "state" -> {
                    RuntimeState(emptyList(), emptyList())
                }

                "savePreferences" -> {
                    emptyMap<String, Any?>()
                }

                "details", "updateDetails" -> {
                    gate?.await(5, TimeUnit.SECONDS)
                    val previous = (args!![0] as? MangaDetails)?.manga ?: error("details by reference are not expected")
                    val id = previous.reference.id
                    refreshed += id
                    during(id)
                    if (id in challenged) {
                        throw SourceFailure(
                            "INTERVENTION_REQUIRED",
                            true,
                            SourceWork("operation-$id", SourceWorkState.WAITING, "session", 1, "verification-$id"),
                        )
                    }
                    failing[id]?.let { throw it }
                    if (id in refusing) throw SourceFailure("SERVER_BLOCKED", true)
                    MangaDetails(previous, listed.getValue(id), "fixture-a")
                }

                else -> {
                    error("unexpected runtime call ${method.name}")
                }
            }
        } as SourceRuntime

    /** Each record with the context it was written in, as `check=…|source=…|message`. */
    private class RecordingLog : WorkLog {
        val records = CopyOnWriteArrayList<String>()
        private val context = ThreadLocal.withInitial { emptyMap<String, String>() }

        override fun <T> within(
            context: Map<String, String>,
            block: () -> T,
        ): T {
            val previous = this.context.get()
            this.context.set(previous + context)
            try {
                return block()
            } finally {
                this.context.set(previous)
            }
        }

        override fun warn(message: String) {
            records += record("WARN", message)
        }

        override fun info(message: String) {
            records += record("INFO", message)
        }

        private fun record(
            level: String,
            message: String,
        ): String {
            val current = context.get()
            return "$level|check=${current["check"].orEmpty()}|source=${current["source"].orEmpty()}|$message"
        }
    }

    private inner class Context {
        val database =
            PersistenceFixture(
                directory.resolve("checks-${UUID.randomUUID()}.sqlite"),
                now = { time },
            ).also { it.installFixtureSource("toon") }
        val repositories = BusinessRepositories(database)
        val library = libraryRepository(database, { time }, ZoneOffset.UTC)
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
        val store = database.bean<ChapterCheckStore>()
        val categories = database.bean<CategoryStore>()
        val finished = CopyOnWriteArrayList<ChapterDiscovery>()
        val log = RecordingLog()
        var coordinator = coordinator()

        fun coordinator() =
            ChapterCheckCoordinator(store, sources, categories, { time }, ZoneOffset.UTC, sourceFinished = { finished += it }, log = log)

        /** Adds a work listing two chapters released [gap] days apart, the latest today; [gap] 0 releases both today. */
        fun add(
            id: String,
            status: String? = null,
            gap: Long = 0,
        ): String {
            listed[id] = listOf(chapter(id, 2, time), chapter(id, 1, time - gap * day))
            return library.add(CatalogSnapshot(MangaDetails(manga(id, status), listed.getValue(id), "fixture-a"), time)).libraryId
        }

        fun user(name: String): String {
            val user = User(UUID.randomUUID().toString(), Username.parse(name), UserRole.READER, false, 1, 1, 1)
            database.bean<UserStore>().create(user, "hash")
            return user.id
        }

        fun await(run: ChapterCheckRun): ChapterCheckRun {
            val deadline = System.currentTimeMillis() + 10_000
            while (store.running()?.id == run.id) {
                check(System.currentTimeMillis() < deadline) { "check did not finish" }
                Thread.sleep(20)
            }
            return checkNotNull(store.latestFinished())
        }

        /**
         * Waits for [run] as [await] does, then for its last log record: the run is recorded as finished
         * before that record is written, on the run's own thread.
         */
        fun awaitLogged(run: ChapterCheckRun): ChapterCheckRun {
            val finished = await(run)
            val deadline = System.currentTimeMillis() + 10_000
            while (log.records.none { it.startsWith("INFO|check=${run.id}|") && "Chapter check run finished" in it }) {
                check(System.currentTimeMillis() < deadline) { "check did not log its end" }
                Thread.sleep(20)
            }
            return finished
        }

        /** Runs [block] and waits for the run it starts, if any; answers it. */
        fun runOf(block: () -> Unit): ChapterCheckRun? {
            val before = store.latestFinished()?.id
            block()
            val run = store.running() ?: store.latestFinished()?.takeIf { it.id != before } ?: return null
            return await(run)
        }

        val errors = database.bean<LibraryUpdateErrorStore>()

        /** The pending errors by work title. */
        fun pending(): Map<String, PendingUpdateError> = errors.pending().associateBy { it.work.title }

        fun items(run: ChapterCheckRun): List<ChapterCheckItem> = checkNotNull(store.items(run.id, null, 100)).items
    }

    @Test
    fun `automatic updates fire every 12 hours by default, once per cron time, and never while off`() {
        val context = Context()
        assertEquals(ChapterCheckSettings.DEFAULT_CRON, context.coordinator.settings().cron)
        assertTrue(context.coordinator.settings().enabled)
        // A new installation has attended no cron time yet: the first one fires at once.
        assertEquals(time, context.coordinator.nextScheduledAt())
        assertNotNull(context.runOf { context.coordinator.tick() })
        assertNull(context.runOf { context.coordinator.tick() }, "the same cron time fires once")
        assertEquals(listOf(time + 4 * hour, time + 16 * hour), context.coordinator.nextFires(2))

        time += 4 * hour
        val noon = context.runOf { context.coordinator.tick() }
        assertEquals(DiscoveryOrigin.SCHEDULED, noon?.origin)

        context.coordinator.saveSettings(ChapterCheckSettings(enabled = false))
        time += 12 * hour
        assertNull(context.runOf { context.coordinator.tick() })
        assertTrue(context.coordinator.nextFires().isEmpty())
        assertNull(context.coordinator.nextScheduledAt())
        context.coordinator.close()
    }

    @Test
    fun `saving another cron or turning the updates back on never fires by itself`() {
        val context = Context()
        context.runOf { context.coordinator.tick() }
        time += 2 * hour
        context.coordinator.saveSettings(ChapterCheckSettings(cron = "0 6 * * *"))
        assertNull(context.runOf { context.coordinator.tick() })
        val tomorrow6 = ZonedDateTime.of(2027, 1, 16, 6, 0, 0, 0, ZoneOffset.UTC).toInstant().toEpochMilli()
        assertEquals(tomorrow6, context.coordinator.nextScheduledAt())

        context.coordinator.saveSettings(ChapterCheckSettings(enabled = false, cron = "0 6 * * *"))
        time += 3 * day
        context.coordinator.saveSettings(ChapterCheckSettings(cron = "0 6 * * *"))
        assertNull(context.runOf { context.coordinator.tick() })
        context.coordinator.close()
    }

    @Test
    fun `cron times missed while the server was down make one run`() {
        val context = Context()
        context.runOf { context.coordinator.tick() }
        context.coordinator.close()
        time += 3 * day
        context.coordinator = context.coordinator()
        assertNotNull(context.runOf { context.coordinator.tick() })
        assertNull(context.runOf { context.coordinator.tick() })
        context.coordinator.close()
    }

    @Test
    fun `a cron time during another run waits as one pending run`() {
        val context = Context()
        context.runOf { context.coordinator.tick() }
        context.add("a")
        gate = CountDownLatch(1)
        val manual =
            context.coordinator.startManual(
                context.library
                    .library()
                    .single()
                    .libraryId,
            )
        time += 12 * hour
        context.coordinator.tick()
        time += 12 * hour
        context.coordinator.tick()
        assertEquals(manual.id, context.store.running()?.id)
        assertTrue(context.store.firePending())
        assertEquals(time, context.coordinator.nextScheduledAt())
        gate?.countDown()
        gate = null
        context.await(manual)
        val pending = context.runOf { context.coordinator.tick() }
        assertEquals(DiscoveryOrigin.SCHEDULED, pending?.origin)
        assertFalse(context.store.firePending())
        assertNull(context.runOf { context.coordinator.tick() })
        context.coordinator.close()
    }

    @Test
    fun `a library run checks only due works the selection admits and records news`() {
        val context = Context()
        context.coordinator.saveSettings(unfollowed)
        val a = context.add("a")
        context.add("done", status = "completed")
        context.add("paused", status = "hiatus")
        context.add("gone", status = "cancelled")
        val later = context.add("later")
        context.coordinator.saveMode(later, CheckIntervalMode.FIXED, 30)
        assertEquals(today().plusDays(1), context.store.schedule(a).predictedDate)

        time += day
        listed["a"] = listOf(chapter("a", 3, time)) + listed.getValue("a")
        val run = context.await(context.coordinator.startManual())
        assertEquals(DiscoveryOrigin.MANUAL, run.origin)
        assertEquals(listOf("a"), refreshed.toList())
        assertEquals(listOf(CheckOutcome.CHECKED), context.items(run).map { it.outcome })
        assertEquals(1, context.items(run).single().discovered)
        assertEquals(1, run.counts.withNews)
        assertEquals(
            listOf("a-3"),
            context.finished
                .single()
                .chapters
                .map { it.reference.id },
        )
        // The new chapter moved the forecast: the median of 0 and 1 day is 0, at least one day.
        assertEquals(today().plusDays(1), context.store.schedule(a).predictedDate)

        // Not due again today: the next library run checks nothing.
        refreshed.clear()
        val again = context.await(context.coordinator.startManual())
        assertTrue(refreshed.isEmpty())
        assertEquals(0, again.counts.total)

        // Skipping a status can be turned off.
        context.coordinator.saveSettings(unfollowed.copy(skipCompleted = false))
        time += day
        context.await(context.coordinator.startManual())
        assertEquals(setOf("a", "done"), refreshed.toSet())
        context.coordinator.close()
    }

    @Test
    fun `a work without news stays due and a new chapter moves its forecast`() {
        val context = Context()
        context.coordinator.saveSettings(unfollowed)
        val a = context.add("a", gap = 7)
        val due = today().plusDays(7)
        assertEquals(due, context.store.schedule(a).predictedDate)
        time += 9 * day
        context.await(context.coordinator.startManual())
        assertEquals(due, context.store.schedule(a).predictedDate)
        context.await(context.coordinator.startManual())
        assertEquals(listOf("a", "a"), refreshed.toList())

        listed["a"] = listOf(chapter("a", 3, time)) + listed.getValue("a")
        context.await(context.coordinator.startManual(a))
        // Gaps of 9 and 7 days: the lower middle value is 7.
        assertEquals(today().plusDays(7), context.store.schedule(a).predictedDate)
        context.coordinator.close()
    }

    @Test
    fun `reading options skip works nobody follows or nobody caught up on`() {
        val context = Context()
        val a = context.add("a")
        time += day
        context.await(context.coordinator.startManual())
        assertTrue(refreshed.isEmpty(), "nobody follows the work")

        val ana = context.user("ana")
        val bia = context.user("bia")
        context.database.bean<PersonalLibraryStore>().add(ana, setOf(a))
        context.database.bean<PersonalLibraryStore>().add(bia, setOf(a))
        context.await(context.coordinator.startManual())
        assertTrue(refreshed.isEmpty(), "nobody started reading")

        val progress = context.database.bean<ReadingProgressStore>()
        progress.markRead(ana, listOf(ChapterIdentity("toon", "a", "a-1")))
        context.await(context.coordinator.startManual())
        assertTrue(refreshed.isEmpty(), "every follower has unread chapters")
        context.coordinator.saveSettings(ChapterCheckSettings(skipUnread = false))
        context.await(context.coordinator.startManual())
        assertEquals(listOf("a"), refreshed.toList())

        refreshed.clear()
        context.coordinator.saveSettings(ChapterCheckSettings())
        progress.markRead(bia, listOf(ChapterIdentity("toon", "a", "a-1"), ChapterIdentity("toon", "a", "a-2")))
        context.await(context.coordinator.startManual())
        assertEquals(listOf("a"), refreshed.toList(), "one follower read every chapter")
        context.coordinator.close()
    }

    @Test
    fun `another variant of a read chapter number leaves its follower caught up`() {
        val context = Context()
        val a = context.add("a")
        val ana = context.user("ana")
        context.database.bean<PersonalLibraryStore>().add(ana, setOf(a))
        val progress = context.database.bean<ReadingProgressStore>()
        val read = listOf(ChapterIdentity("toon", "a", "a-1"), ChapterIdentity("toon", "a", "a-2"))
        progress.markRead(ana, read)
        val variant = Chapter(SourceReference("toon", "a-2v2", """{"id":"a-2v2"}"""), "a", "Capítulo 2v2", "2")
        listed["a"] = listOf(variant) + listed.getValue("a")
        context.await(context.coordinator.startManual(a))
        refreshed.clear()

        time += 2 * day
        context.await(context.coordinator.startManual())
        assertEquals(listOf("a"), refreshed.toList(), "the new variant is shown with the read mark of the other")

        // The downloaded variant is the one shown.
        context.repositories.register(
            DownloadedOutputs.chapter("copy", "library/manga-work-12345678/chapter-copy.cbz", "a-2", sourceId = "toon", mangaId = "a"),
        )
        context.await(context.coordinator.startManual())
        assertEquals(listOf("a", "a"), refreshed.toList(), "the read downloaded variant is shown")

        progress.markUnread(ana, listOf(read.last()))
        context.await(context.coordinator.startManual())
        assertEquals(listOf("a", "a"), refreshed.toList(), "no variant of the number is read")
        context.coordinator.close()
    }

    @Test
    fun `an excluded category and a disabled work stay out of library runs, a run of one work forces them`() {
        val context = Context()
        context.coordinator.saveSettings(unfollowed)
        val a = context.add("a")
        val b = context.add("b")
        val paused = context.categories.create("Pausado")
        context.categories.assign(a, setOf(paused.id))
        context.categories.saveRule(CategoryUse.CHECK.key, CategoryRule(exclude = setOf(paused.id)))
        context.coordinator.saveMode(b, CheckIntervalMode.DISABLED, null)
        assertNull(context.store.schedule(b).predictedDate)
        time += day
        context.await(context.coordinator.startManual())
        assertTrue(refreshed.isEmpty())

        context.await(context.coordinator.startManual(b))
        context.await(context.coordinator.startManual(a))
        assertEquals(listOf("b", "a"), refreshed.toList())
        context.coordinator.close()
    }

    @Test
    fun `an intervention skips the rest of its source`() {
        val context = Context()
        context.coordinator.saveSettings(unfollowed)
        context.add("a")
        context.add("b")
        context.add("c")
        challenged += "b"
        time += day
        val run = context.await(context.coordinator.startManual())
        val byWork = context.items(run).associateBy { it.title }
        assertEquals(CheckOutcome.CHECKED, byWork.getValue("Obra a").outcome)
        assertEquals(CheckOutcome.SKIPPED, byWork.getValue("Obra b").outcome)
        assertEquals("INTERVENTION_REQUIRED", byWork.getValue("Obra b").reason)
        assertEquals(CheckOutcome.SKIPPED, byWork.getValue("Obra c").outcome)
        assertEquals(listOf("a", "b"), refreshed.toList())
        assertEquals(1, run.counts.checked)
        assertEquals(2, run.counts.skipped)
        // The work that met the block waits for its verification and is no error yet; the rest wait for nothing.
        assertTrue(context.pending().isEmpty())
        assertEquals(setOf("verification-b"), context.errors.waitingInterventions())
        context.coordinator.close()
    }

    @Test
    fun `a failed work becomes its only pending error and keeps the status of an HTTP failure`() {
        val context = Context()
        context.coordinator.saveSettings(unfollowed)
        context.add("a")
        context.add("b")
        context.add("c")
        failing["a"] = SourceFailure("HTTP_ERROR", false, SourceWork("op", SourceWorkState.FAILED, "", 1, httpStatus = 404))
        failing["b"] = SourceFailure("NO_CHAPTERS")
        time += day
        val run = context.await(context.coordinator.startManual())
        assertEquals(CheckRunScope.LIBRARY, run.scope)
        assertEquals(2 to 1, run.counts.failed to run.counts.checked)
        assertEquals(404, context.items(run).first { it.title == "Obra a" }.httpStatus)
        val pending = context.pending()
        assertEquals(setOf("Obra a", "Obra b"), pending.keys)
        assertEquals("HTTP_ERROR" to 404, pending.getValue("Obra a").let { it.code to it.httpStatus })
        assertEquals("NO_CHAPTERS" to null, pending.getValue("Obra b").let { it.code to it.httpStatus })
        assertEquals(time, pending.getValue("Obra a").failedAt)

        // A later run that succeeds removes the error by itself; another failure replaces its reason.
        failing["b"] = failing.getValue("a")
        failing.remove("a")
        time += hour
        context.await(context.coordinator.startManual())
        val left = context.pending()
        assertEquals(setOf("Obra b"), left.keys)
        assertEquals(Triple("HTTP_ERROR", 404, time), left.getValue("Obra b").let { Triple(it.code, it.httpStatus, it.failedAt) })
        context.coordinator.close()
    }

    @Test
    fun `a work skipped by the block of another keeps its earlier error`() {
        val context = Context()
        context.coordinator.saveSettings(unfollowed)
        context.add("a")
        context.add("b")
        failing["b"] = SourceFailure("TIMEOUT", true)
        time += day
        context.await(context.coordinator.startManual())
        val before = context.pending().getValue("Obra b")
        refusing += "a"
        time += hour
        context.await(context.coordinator.startManual())
        assertEquals(before, context.pending().getValue("Obra b"))
        assertEquals("SERVER_BLOCKED", context.pending().getValue("Obra a").code)
        context.coordinator.close()
    }

    @Test
    fun `a failure overtaken by an update or a migration of the work leaves no error`() {
        val context = Context()
        val a = context.add("a")
        failing["a"] = SourceFailure("TIMEOUT", true)
        time += day
        during = {
            time++
            val entry = checkNotNull(context.library.entryById(a))
            val details = MangaDetails(manga("a"), listed.getValue("a"), "fixture-a")
            assertTrue(context.library.updateSnapshot(entry.identity, entry.membershipRevision, CatalogSnapshot(details, time)))
        }
        val run = context.await(context.coordinator.startManual(a))
        assertEquals(CheckRunScope.WORK, run.scope)
        assertEquals(1, run.counts.failed)
        assertTrue(context.pending().isEmpty(), "the list was updated after the query started")

        during = {
            val entry = checkNotNull(context.library.entryById(a))
            val details = MangaDetails(manga("a2"), listOf(chapter("a2", 1)), "fixture-a")
            // The list of the target was read before this check started.
            context.library.migrate(a, entry.bindingRevision, CatalogSnapshot(details, time - hour), "fixture-a")
        }
        context.await(context.coordinator.startManual(a))
        assertTrue(context.pending().isEmpty(), "the failure belongs to the previous source")
        context.coordinator.close()
    }

    @Test
    fun `a retry checks only the given works, ignoring every rule, and never moves the cron`() {
        val context = Context()
        context.coordinator.saveSettings(unfollowed)
        context.runOf { context.coordinator.tick() }
        val a = context.add("a", status = "completed")
        val b = context.add("b")
        context.add("c")
        val excluded = context.categories.create("Fora")
        context.categories.assign(b, setOf(excluded.id))
        context.categories.saveRule(CategoryUse.CHECK.key, CategoryRule(exclude = setOf(excluded.id)))
        context.coordinator.saveMode(b, CheckIntervalMode.DISABLED, null)
        val fires = context.coordinator.nextFires()

        // Neither work is due today.
        val run = context.await(context.coordinator.startRetry(listOf(b, a, "missing")))
        assertEquals(CheckRunScope.RETRY, run.scope)
        assertEquals(DiscoveryOrigin.MANUAL, run.origin)
        assertNull(run.libraryId)
        assertEquals(listOf("b", "a"), refreshed.toList())
        assertEquals(2, run.counts.checked)
        assertEquals(fires, context.coordinator.nextFires())
        assertEquals(
            AutomationFailure.NOTHING_TO_RETRY,
            assertThrows<AutomationFailure> { context.coordinator.startRetry(listOf("missing")) }.code,
        )

        // A block stops the rest of the source, as in any run.
        refreshed.clear()
        refusing += "a"
        val blocked = context.await(context.coordinator.startRetry(listOf(a, b)))
        assertEquals(listOf("a"), refreshed.toList())
        assertEquals(1 to 1, blocked.counts.failed to blocked.counts.skipped)

        gate = CountDownLatch(1)
        val running = context.coordinator.startRetry(listOf(b))
        assertEquals(
            AutomationFailure.CHECK_ALREADY_RUNNING,
            assertThrows<AutomationFailure> { context.coordinator.startRetry(listOf(a)) }.code,
        )
        gate?.countDown()
        context.await(running)
        gate = null
        context.coordinator.close()
    }

    @Test
    fun `a source that blocks the server fails the work that met it and skips the rest with that reason`() {
        val context = Context()
        context.coordinator.saveSettings(unfollowed)
        context.add("a")
        context.add("b")
        refusing += "a"
        time += day
        val run = context.await(context.coordinator.startManual())
        val byWork = context.items(run).associateBy { it.title }
        assertEquals(CheckOutcome.FAILED, byWork.getValue("Obra a").outcome)
        assertEquals("SERVER_BLOCKED", byWork.getValue("Obra a").reason)
        assertEquals(CheckOutcome.SKIPPED, byWork.getValue("Obra b").outcome)
        assertEquals("SERVER_BLOCKED", byWork.getValue("Obra b").reason)
        assertEquals(listOf("a"), refreshed.toList(), "the rest of the source is not queried")
        assertEquals("SERVER_BLOCKED", context.pending().getValue("Obra a").code)
        assertEquals(setOf("Obra a"), context.pending().keys)
        assertTrue(context.errors.waitingInterventions().isEmpty())
        context.coordinator.close()
    }

    @Test
    fun `a site that makes its visitors wait fails the work that met it, asks nobody and is not queried again`() {
        val context = Context()
        context.coordinator.saveSettings(unfollowed)
        context.add("a")
        context.add("b")
        failing["a"] = SourceFailure("SOURCE_LIMITED", pausedUntil = time + day)
        time += day
        val run = context.await(context.coordinator.startManual())
        val byWork = context.items(run).associateBy { it.title }
        assertEquals(CheckOutcome.FAILED to "SOURCE_LIMITED", byWork.getValue("Obra a").let { it.outcome to it.reason })
        assertEquals(CheckOutcome.SKIPPED to "SOURCE_LIMITED", byWork.getValue("Obra b").let { it.outcome to it.reason })
        assertEquals(listOf("a"), refreshed.toList())
        assertEquals("SOURCE_LIMITED", context.pending().getValue("Obra a").code)
        assertTrue(context.errors.waitingInterventions().isEmpty())
        context.coordinator.close()
    }

    @Test
    fun `the works of a run are listed page by page in check order`() {
        val context = Context()
        context.coordinator.saveSettings(unfollowed)
        listOf("a", "b", "c").forEach { context.add(it) }
        time += day
        val run = context.await(context.coordinator.startManual())
        val first = checkNotNull(context.coordinator.items(run.id, null, 2))
        assertEquals(listOf("Obra a", "Obra b"), first.items.map { it.title })
        val second = checkNotNull(context.coordinator.items(run.id, first.next, 2))
        assertEquals(listOf("Obra c"), second.items.map { it.title })
        assertNull(second.next)
        assertNull(context.coordinator.items("missing", null, 2))
        context.coordinator.close()
    }

    @Test
    fun `a manual run during another is refused and an interrupted manual run is closed at startup`() {
        val context = Context()
        context.coordinator.saveSettings(unfollowed)
        val a = context.add("a")
        gate = CountDownLatch(1)
        val run = context.coordinator.startManual(a)
        assertEquals(AutomationFailure.CHECK_ALREADY_RUNNING, assertThrows<AutomationFailure> { context.coordinator.startManual() }.code)
        gate?.countDown()
        context.await(run)
        gate = null

        assertNotNull(context.store.start("orphan", DiscoveryOrigin.MANUAL, null, time))
        val restarted = context.coordinator()
        assertNull(context.store.running())
        assertEquals(CheckRunState.INTERRUPTED, context.store.latestFinished()?.state)
        restarted.close()
        context.coordinator.close()
    }

    @Test
    fun `an automatic run interrupted by a restart resumes with the works it had not checked`() {
        val context = Context()
        context.coordinator.saveSettings(unfollowed)
        context.coordinator.tick()
        context.await(checkNotNull(context.store.running() ?: context.store.latestFinished()))
        val a = context.add("a")
        val b = context.add("b")
        context.coordinator.close()

        val planned = listOf(a, b).map { ChapterCheckItem(it, "Obra $it", "toon", CheckOutcome.PENDING, at = time) }
        val run = checkNotNull(context.store.start("interrupted", DiscoveryOrigin.SCHEDULED, null, time, planned))
        context.store.record(run.id, ChapterCheckItem(a, "Obra a", "toon", CheckOutcome.CHECKED, at = time))
        assertEquals(listOf(b), context.store.pendingWorks(run.id))

        context.coordinator = context.coordinator()
        val resumed = context.await(run)
        assertEquals("interrupted", resumed.id)
        assertEquals(CheckRunState.COMPLETED, resumed.state)
        assertEquals(listOf("b"), refreshed.toList())
        assertEquals(2, resumed.counts.checked)
        assertEquals(0, resumed.counts.pending)

        // A planned work that left the library while the server was down fails in the run and is no pending error.
        context.coordinator.close()
        val gone = listOf(ChapterCheckItem("gone", "Obra gone", "toon", CheckOutcome.PENDING, at = time))
        val second = checkNotNull(context.store.start("second", DiscoveryOrigin.SCHEDULED, null, time, gone))
        context.coordinator = context.coordinator()
        val ended = context.await(second)
        assertEquals("LIBRARY_NOT_FOUND", context.items(ended).single().reason)
        assertTrue(context.pending().isEmpty())
        context.coordinator.close()
    }

    @Test
    fun `admission and migration plan the predicted date from the baseline list, keeping the check mode`() {
        val context = Context()
        val admitted = today()
        val a = context.add("a")
        assertEquals(admitted.plusDays(1), context.store.schedule(a).predictedDate)

        context.coordinator.saveMode(a, CheckIntervalMode.FIXED, 3)
        assertEquals(admitted.plusDays(3), context.store.schedule(a).predictedDate)
        time += 10 * day
        val entry = checkNotNull(context.library.entryById(a))
        listed["a2"] = listOf(chapter("a2", 1))
        context.library.migrate(
            a,
            entry.bindingRevision,
            CatalogSnapshot(MangaDetails(manga("a2"), listed.getValue("a2"), "fixture-a"), time),
            "fixture-a",
        )
        val migrated = context.store.schedule(a)
        assertEquals(CheckIntervalMode.FIXED, migrated.mode)
        assertEquals(3, migrated.fixedDays)
        assertEquals(today().plusDays(3), migrated.predictedDate)
        context.coordinator.close()
    }

    @Test
    fun `works without a predicted date get one at startup, except those with checks turned off`() {
        val context = Context()
        val admitted = today()
        val a = context.add("a", gap = 7)
        val b = context.add("b")
        context.coordinator.saveMode(b, CheckIntervalMode.DISABLED, null)
        context.store.saveSchedule(context.store.schedule(a).copy(intervalDays = null, predictedDate = null))
        context.coordinator.close()
        time += 2 * day

        val restarted = context.coordinator()
        val planned = context.store.schedule(a)
        assertEquals(CheckIntervalMode.AUTO, planned.mode)
        assertEquals(7, planned.intervalDays)
        assertEquals(admitted.plusDays(7), planned.predictedDate)
        assertNull(context.store.schedule(b).predictedDate)
        assertNotEquals(CheckRunState.RUNNING, context.store.latestFinished()?.state)
        restarted.close()
    }

    @Test
    fun `runs log their start and end, each work and every due work a filter left out`() {
        val context = Context()
        context.coordinator.saveSettings(ChapterCheckSettings(skipNotStarted = false))
        val a = context.add("a")
        val paused = context.add("paused", status = "hiatus")
        val later = context.add("later")
        val excluded = context.add("excluded")
        val off = context.add("off")
        val category = context.categories.create("Pausado")
        context.categories.assign(excluded, setOf(category.id))
        context.categories.saveRule(CategoryUse.CHECK.key, CategoryRule(exclude = setOf(category.id)))
        context.coordinator.saveMode(later, CheckIntervalMode.FIXED, 30)
        context.coordinator.saveMode(off, CheckIntervalMode.DISABLED, null)
        context.coordinator.saveSettings(ChapterCheckSettings(skipUnread = false, skipNotStarted = false))
        challenged += "a"
        time += day

        val run = context.awaitLogged(context.coordinator.startManual())
        val records = context.log.records.toList()
        val check = "check=${run.id}"
        assertEquals(
            "INFO|$check|source=|Chapter check run started origin=MANUAL scope=library works=1 leftOut=2 notDue=1 disabled=1",
            records.first(),
        )
        assertTrue("INFO|$check|source=toon|Chapter check left out library=$paused filter=STATUS_HIATUS" in records, records.toString())
        assertTrue("INFO|$check|source=toon|Chapter check left out library=$excluded filter=CATEGORY" in records, records.toString())
        assertTrue(records.none { it.contains("library=$later") || it.contains("library=$off") }, records.toString())
        assertTrue(
            "WARN|$check|source=toon|Chapter check work skipped library=$a reason=INTERVENTION_REQUIRED; skipping the rest of the source" in
                records,
            records.toString(),
        )
        assertEquals(
            "INFO|$check|source=|Chapter check run finished origin=MANUAL state=COMPLETED works=1 checked=0 withNews=0 failed=0 " +
                "skipped=1 pending=0",
            records.last(),
        )

        challenged.clear()
        context.log.records.clear()
        val single = context.awaitLogged(context.coordinator.startManual(a))
        assertEquals(
            listOf(
                "INFO|check=${single.id}|source=|Chapter check run started origin=MANUAL scope=work library=$a works=1",
                "INFO|check=${single.id}|source=toon|Chapter check work checked library=$a discovered=0",
                "INFO|check=${single.id}|source=|Chapter check run finished origin=MANUAL state=COMPLETED works=1 checked=1 " +
                    "withNews=0 failed=0 skipped=0 pending=0",
            ),
            context.log.records.toList(),
        )
        context.coordinator.close()
    }
}
