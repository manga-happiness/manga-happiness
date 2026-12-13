package app.mangahappiness.infrastructure.storage

import app.mangahappiness.application.AutomationFailure
import app.mangahappiness.application.SourceFailure
import app.mangahappiness.application.SourceRuntime
import app.mangahappiness.application.models.RuntimeState
import app.mangahappiness.application.services.ChapterCheckCoordinator
import app.mangahappiness.application.services.SourceService
import app.mangahappiness.application.stores.CategoryStore
import app.mangahappiness.application.stores.ChapterCheckStore
import app.mangahappiness.domain.models.catalog.CatalogSnapshot
import app.mangahappiness.domain.models.catalog.Chapter
import app.mangahappiness.domain.models.catalog.Manga
import app.mangahappiness.domain.models.catalog.MangaDetails
import app.mangahappiness.domain.models.library.CategoryRule
import app.mangahappiness.domain.models.library.CategoryUse
import app.mangahappiness.domain.models.library.ChapterCheckRun
import app.mangahappiness.domain.models.library.ChapterCheckSettings
import app.mangahappiness.domain.models.library.ChapterDiscovery
import app.mangahappiness.domain.models.library.CheckIntervalMode
import app.mangahappiness.domain.models.library.CheckOutcome
import app.mangahappiness.domain.models.library.CheckRunState
import app.mangahappiness.domain.models.library.DiscoveryOrigin
import app.mangahappiness.domain.models.library.LibraryRuleViolation
import app.mangahappiness.domain.models.source.SourceDescriptor
import app.mangahappiness.domain.models.source.SourceReference
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir
import java.lang.reflect.Proxy
import java.nio.file.Path
import java.time.ZoneOffset
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@WithPersistence
class ChapterCheckCoordinatorTest {
    @TempDir lateinit var directory: Path
    private var time = 1_800_000_000_000L
    private val day = 86_400_000L

    /** Chapters each work lists right now, by manga ID, newest first. */
    private val listed = mutableMapOf<String, List<Chapter>>()

    /** Works whose next refresh needs a human intervention. */
    private val challenged = mutableSetOf<String>()

    private val refusing = mutableSetOf<String>()
    private val refreshed = CopyOnWriteArrayList<String>()

    @Volatile private var gate: CountDownLatch? = null

    private fun chapter(
        manga: String,
        number: Int,
    ) = Chapter(SourceReference("toon", "$manga-$number", """{"id":"$manga-$number"}"""), manga, "Capítulo $number", "$number")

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
                    if (id in challenged) throw SourceFailure("INTERVENTION_REQUIRED", true)
                    if (id in refusing) throw SourceFailure("SERVER_BLOCKED", true)
                    MangaDetails(previous, listed.getValue(id), "fixture-a")
                }

                else -> {
                    error("unexpected runtime call ${method.name}")
                }
            }
        } as SourceRuntime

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
        val coordinator =
            ChapterCheckCoordinator(store, sources, categories, { time }, ZoneOffset.UTC, sourceFinished = { finished += it })

        fun add(
            id: String,
            status: String? = null,
        ): String {
            listed[id] = listOf(chapter(id, 2), chapter(id, 1))
            return library.add(CatalogSnapshot(MangaDetails(manga(id, status), listed.getValue(id), "fixture-a"), time)).libraryId
        }

        fun await(run: ChapterCheckRun): ChapterCheckRun {
            val deadline = System.currentTimeMillis() + 10_000
            while (store.running()?.id == run.id) {
                check(System.currentTimeMillis() < deadline) { "check did not finish" }
                Thread.sleep(20)
            }
            return checkNotNull(store.latestFinished())
        }
    }

    @Test
    fun `the schedule runs every 24 hours by default, can be turned off and accepts only the offered intervals`() {
        val context = Context()
        assertEquals(24, context.coordinator.settings().intervalHours)
        // Never scheduled yet: the first run is due at once.
        assertEquals(time, context.coordinator.nextScheduledAt())
        context.coordinator.saveSettings(ChapterCheckSettings(null))
        assertNull(context.coordinator.nextScheduledAt())
        context.coordinator.tick()
        assertNull(context.store.running())
        assertThrows<LibraryRuleViolation> { ChapterCheckSettings(5) }
        context.coordinator.saveSettings(ChapterCheckSettings(24))
        assertEquals(time, context.coordinator.nextScheduledAt())
        context.coordinator.close()
    }

    @Test
    fun `a scheduled run checks due works, records discoveries and plans the next check`() {
        val context = Context()
        val a = context.add("a")
        context.add("done", status = "completed")
        val initial = context.store.schedule(a)
        assertEquals(7, initial.intervalDays)
        assertTrue(checkNotNull(initial.nextCheckAt) > time)
        time = checkNotNull(initial.nextCheckAt)
        listed["a"] = listOf(chapter("a", 3)) + listed.getValue("a")
        context.coordinator.saveSettings(ChapterCheckSettings(24))
        context.coordinator.tick()
        val run = context.await(checkNotNull(context.store.running() ?: context.store.latestFinished()))

        assertEquals(CheckRunState.COMPLETED, run.state)
        assertEquals(listOf("a"), refreshed.toList())
        assertEquals(listOf(CheckOutcome.CHECKED), run.items.map { it.outcome })
        assertEquals(1, run.items.single().discovered)
        assertEquals(DiscoveryOrigin.SCHEDULED, run.origin)
        assertEquals(
            listOf("a-3"),
            context.finished
                .single()
                .chapters
                .map { it.reference.id },
        )
        val schedule = context.store.schedule(a)
        assertNotNull(schedule.intervalDays)
        assertTrue(checkNotNull(schedule.nextCheckAt) > time)
        assertEquals(time + 24 * 3_600_000L, context.coordinator.nextScheduledAt())

        // Not due again yet: the next scheduled run checks nothing.
        refreshed.clear()
        time += 24 * 3_600_000L
        context.coordinator.tick()
        context.await(checkNotNull(context.store.running() ?: context.store.latestFinished()))
        assertTrue(refreshed.isEmpty())
        context.coordinator.close()
    }

    @Test
    fun `an excluded category and a disabled work stay out of scheduled runs but not of manual ones`() {
        val context = Context()
        val a = context.add("a")
        val b = context.add("b")
        val paused = context.categories.create("Pausado")
        context.categories.assign(a, setOf(paused.id))
        context.categories.saveRule(CategoryUse.CHECK.key, CategoryRule(exclude = setOf(paused.id)))
        context.coordinator.saveMode(b, CheckIntervalMode.DISABLED, null)
        time = checkNotNull(context.store.schedule(a).nextCheckAt)
        context.coordinator.saveSettings(ChapterCheckSettings(12))
        context.coordinator.tick()
        context.await(checkNotNull(context.store.running() ?: context.store.latestFinished()))
        assertTrue(refreshed.isEmpty())

        context.await(context.coordinator.startManual(b))
        assertEquals(listOf("b"), refreshed.toList())
        context.coordinator.close()
    }

    @Test
    fun `an intervention skips the rest of its source`() {
        val context = Context()
        context.add("a")
        context.add("b")
        context.add("c")
        challenged += "b"
        val run = context.await(context.coordinator.startManual())
        val byWork = run.items.associateBy { it.title }
        assertEquals(CheckOutcome.CHECKED, byWork.getValue("Obra a").outcome)
        assertEquals(CheckOutcome.SKIPPED, byWork.getValue("Obra b").outcome)
        assertEquals("INTERVENTION_REQUIRED", byWork.getValue("Obra b").reason)
        assertEquals(CheckOutcome.SKIPPED, byWork.getValue("Obra c").outcome)
        assertEquals(listOf("a", "b"), refreshed.toList())
        context.coordinator.close()
    }

    @Test
    fun `a source that blocks the server skips its works with that reason and leaves no intervention`() {
        val context = Context()
        context.add("a")
        context.add("b")
        refusing += "a"
        val run = context.await(context.coordinator.startManual())
        val byWork = run.items.associateBy { it.title }
        assertEquals(CheckOutcome.SKIPPED, byWork.getValue("Obra a").outcome)
        assertEquals("SERVER_BLOCKED", byWork.getValue("Obra a").reason)
        assertEquals(CheckOutcome.SKIPPED, byWork.getValue("Obra b").outcome)
        assertEquals("SERVER_BLOCKED", byWork.getValue("Obra b").reason)
        assertEquals(listOf("a"), refreshed.toList(), "the rest of the source is not queried")
        context.coordinator.close()
    }

    @Test
    fun `a manual run during another is refused and an interrupted run is closed at startup`() {
        val context = Context()
        context.add("a")
        gate = CountDownLatch(1)
        val run = context.coordinator.startManual()
        assertEquals(AutomationFailure.CHECK_ALREADY_RUNNING, assertThrows<AutomationFailure> { context.coordinator.startManual() }.code)
        gate?.countDown()
        context.await(run)
        gate = null

        assertNotNull(context.store.start("orphan", DiscoveryOrigin.MANUAL, null, time))
        val restarted = ChapterCheckCoordinator(context.store, context.sources, context.categories, { time }, ZoneOffset.UTC)
        assertNull(context.store.running())
        assertEquals(CheckRunState.INTERRUPTED, context.store.latestFinished()?.state)
        restarted.close()
        context.coordinator.close()
    }

    @Test
    fun `admission and migration plan the next check from the baseline list, keeping the check mode`() {
        val context = Context()
        val admittedAt = time
        val a = context.add("a")
        val today = admittedAt - Math.floorMod(admittedAt, day)
        assertEquals(today + 7 * day, context.store.schedule(a).nextCheckAt)

        context.coordinator.saveMode(a, CheckIntervalMode.FIXED, 3)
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
        assertEquals(today + 13 * day, migrated.nextCheckAt)
        context.coordinator.close()
    }

    @Test
    fun `works without a planned check get one at startup, except those with checks turned off`() {
        val context = Context()
        val admittedAt = time
        val a = context.add("a")
        val b = context.add("b")
        context.coordinator.saveMode(b, CheckIntervalMode.DISABLED, null)
        context.store.saveSchedule(context.store.schedule(a).copy(intervalDays = null, nextCheckAt = null))
        context.coordinator.close()
        time += 2 * day

        val restarted = ChapterCheckCoordinator(context.store, context.sources, context.categories, { time }, ZoneOffset.UTC)
        val planned = context.store.schedule(a)
        assertEquals(CheckIntervalMode.AUTO, planned.mode)
        assertEquals(7, planned.intervalDays)
        assertEquals(admittedAt - Math.floorMod(admittedAt, day) + 7 * day, planned.nextCheckAt)
        assertNull(context.store.schedule(b).nextCheckAt)
        assertNull(context.store.running())
        restarted.close()
    }
}
