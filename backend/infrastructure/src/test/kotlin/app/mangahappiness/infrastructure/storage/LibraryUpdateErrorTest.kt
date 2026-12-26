package app.mangahappiness.infrastructure.storage

import app.mangahappiness.application.AutomationFailure
import app.mangahappiness.application.SourceRuntime
import app.mangahappiness.application.models.CheckAttempt
import app.mangahappiness.application.models.RuntimeState
import app.mangahappiness.application.models.UpdateErrorFilter
import app.mangahappiness.application.models.UpdateErrorGroup
import app.mangahappiness.application.services.ChapterCheckCoordinator
import app.mangahappiness.application.services.DownloadService
import app.mangahappiness.application.services.LibraryCoverService
import app.mangahappiness.application.services.LibraryUpdateErrorService
import app.mangahappiness.application.services.ManagementService
import app.mangahappiness.application.services.SourceService
import app.mangahappiness.application.stores.ChapterCheckStore
import app.mangahappiness.application.stores.LibraryUpdateErrorStore
import app.mangahappiness.domain.models.backup.BackupGroup
import app.mangahappiness.domain.models.catalog.CatalogSnapshot
import app.mangahappiness.domain.models.catalog.Chapter
import app.mangahappiness.domain.models.catalog.Manga
import app.mangahappiness.domain.models.catalog.MangaDetails
import app.mangahappiness.domain.models.library.ChapterCheckItem
import app.mangahappiness.domain.models.library.CheckOutcome
import app.mangahappiness.domain.models.library.CheckRunScope
import app.mangahappiness.domain.models.library.CheckRunState
import app.mangahappiness.domain.models.library.DiscoveryOrigin
import app.mangahappiness.domain.models.library.WorkNsfw
import app.mangahappiness.domain.models.source.SourceDescriptor
import app.mangahappiness.domain.models.source.SourceReference
import app.mangahappiness.domain.models.source.session.Intervention
import app.mangahappiness.infrastructure.backup.sqlite.SqliteBackupDatabase
import app.mangahappiness.infrastructure.storage.exposed.BusinessPersistence
import app.mangahappiness.infrastructure.storage.exposed.adapters.LibraryPersistenceAdapter
import app.mangahappiness.infrastructure.storage.exposed.adapters.LibraryUpdateErrorEvents
import app.mangahappiness.infrastructure.storage.exposed.tables.ServerLibraryEntriesTable
import app.mangahappiness.infrastructure.storage.exposed.tables.SourceInstallationsTable
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.update
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir
import java.lang.reflect.Proxy
import java.nio.file.Path

/** The works whose latest chapter check failed: what records, keeps, settles and removes them. */
@WithPersistence
class LibraryUpdateErrorTest {
    @TempDir lateinit var directory: Path

    private var time = 1_000L
    private val fixture by lazy {
        PersistenceFixture(directory.resolve("business.sqlite"), now = { time }).also { it.installFixtureSource() }
    }
    private val library by lazy { fixture.bean<LibraryPersistenceAdapter>() }
    private val checks by lazy { fixture.bean<ChapterCheckStore>() }
    private val errors by lazy { fixture.bean<LibraryUpdateErrorStore>() }
    private val events by lazy { fixture.bean<LibraryUpdateErrorEvents>() }
    private val repositories by lazy { BusinessRepositories(fixture) }

    /** The verifications the running generation shows. */
    private var live = emptyList<Intervention>()

    /** Only its state may be read: any other call would start the runner. */
    private val runtime =
        Proxy.newProxyInstance(SourceRuntime::class.java.classLoader, arrayOf(SourceRuntime::class.java)) { _, method, _ ->
            when (method.name) {
                "sources" -> listOf(SourceDescriptor("source", "Source", "pt-br", "1.0.0", emptyMap(), "fixture-a"))
                "state" -> RuntimeState(emptyList(), live)
                else -> error("unexpected runtime call ${method.name}")
            }
        } as SourceRuntime
    private val sources by lazy {
        SourceService(
            runtime,
            repositories,
            MemoryTransientCatalog({ time }),
            repositories,
            { time },
            library,
            repositories,
            installations = SourceRepositories(fixture),
        )
    }
    private val coordinator = lazy { ChapterCheckCoordinator(checks, sources, fixture.bean(), { time }) }
    private val log = RecordingWorkLog()
    private val service by lazy {
        val downloads = DownloadService(repositories, repositories, sources)
        LibraryUpdateErrorService(
            errors,
            coordinator.value,
            sources,
            repositories,
            SourceRepositories(fixture),
            ManagementService(repositories, repositories, sources, downloads, repositories),
            LibraryCoverService(runtime, library, fixture.bean()),
            { time },
            log,
        )
    }

    @AfterEach
    fun close() {
        if (coordinator.isInitialized()) coordinator.value.close()
    }

    private fun snapshot(
        id: String,
        chapters: Int = 1,
        title: String = "Obra $id",
    ) = CatalogSnapshot(
        MangaDetails(
            Manga(SourceReference("source", id, "{}"), title),
            (chapters downTo 1).map { Chapter(SourceReference("source", "$id-$it", "{}"), id, "Capítulo $it", "$it") },
            "fixture-a",
        ),
        time,
    )

    private fun add(
        id: String,
        title: String = "Obra $id",
    ): String = library.add(snapshot(id, title = title)).libraryId

    /** Records a run in progress. The service closes interrupted manual runs when it is first built. */
    private fun run(id: String) = checks.start(id, DiscoveryOrigin.MANUAL, null, time)

    /** Records twenty-five newer runs, more than the ones kept. */
    private fun discardOlderRuns() =
        repeat(25) {
            time++
            run("later-$it")
            checks.finish("later-$it", CheckRunState.COMPLETED, time)
        }

    /** Records the failure of [libraryId] in [runId], from a query of its current binding. */
    private fun fail(
        libraryId: String,
        code: String,
        httpStatus: Int? = null,
        runId: String = "run",
    ) = checks.record(
        runId,
        ChapterCheckItem(libraryId, libraryId, "source", CheckOutcome.FAILED, code, at = time, httpStatus = httpStatus),
        CheckAttempt(time, checkNotNull(library.entryById(libraryId)).bindingRevision),
    )

    /** Records that [libraryId] waits for the verification [intervention] opened in [runId]. */
    private fun wait(
        libraryId: String,
        intervention: String,
        runId: String = "run",
    ) = checks.record(
        runId,
        ChapterCheckItem(libraryId, libraryId, "source", CheckOutcome.SKIPPED, "INTERVENTION_REQUIRED", at = time),
        CheckAttempt(time, checkNotNull(library.entryById(libraryId)).bindingRevision, intervention),
    )

    private fun intervention(
        id: String,
        state: String,
        endReason: String? = null,
        revision: Long = 1,
        sourceRevision: String? = "fixture-a",
    ) = Intervention(
        id,
        "session",
        "source",
        state,
        "CHALLENGE",
        emptyList(),
        revision,
        time,
        sourceRevision = sourceRevision,
        endReason = endReason,
    )

    /** Every pending error as `library id to (code, status, time)`. */
    private fun pending() = errors.pending().associate { it.work.libraryId to Triple(it.code, it.httpStatus, it.failedAt) }

    private fun outcome(
        runId: String,
        libraryId: String,
    ) = checkNotNull(checks.items(runId, null, 100)).items.first { it.libraryId == libraryId }.let { it.outcome to it.reason }

    @Test
    fun `runs recorded before the migration get their scope and create no error`() {
        val file = directory.resolve("migrated.sqlite")
        val migrated = PersistenceFixture(file, listOf(BusinessPersistence.MIGRATIONS, "classpath:db/update-errors"))
        val store = migrated.bean<ChapterCheckStore>()
        assertEquals("work-run" to CheckRunScope.WORK, store.latestFinished()?.let { it.id to it.scope })
        val item = checkNotNull(store.items("library-run", null, 10)).items.single()
        assertEquals("HTTP_ERROR" to null, item.reason to item.httpStatus)
        assertEquals(
            listOf(listOf("library-run", "LIBRARY"), listOf("work-run", "WORK")),
            SqliteBackupDatabase.rows(file, "chapter_check_runs", listOf("run_id", "scope")),
        )
        assertEquals(0, migrated.bean<LibraryUpdateErrorStore>().count())
    }

    @Test
    fun `a full backup leaves the pending errors out`() {
        val a = add("a")
        run("run")
        fail(a, "TIMEOUT")
        val copy = directory.resolve("copy.sqlite")
        fixture.persistence.backupSnapshots.snapshot(copy, BackupGroup.entries.toSet())
        val counts = SqliteBackupDatabase.rowCounts(copy)
        assertEquals(1L, counts["server_library_entries"])
        assertEquals(0L, counts["library_update_errors"])
        assertEquals(1, errors.count())
    }

    @Test
    fun `a new failure replaces the previous one and survives the runs that recorded it`() {
        val a = add("a")
        run("run")
        fail(a, "HTTP_ERROR", 503)
        assertEquals(mapOf(a to Triple("HTTP_ERROR", 503, time)), pending())
        time += 10
        fail(a, "NO_CHAPTERS")
        assertEquals(mapOf(a to Triple("NO_CHAPTERS", null, time)), pending())
        checks.finish("run", CheckRunState.COMPLETED, time)
        discardOlderRuns()
        assertNull(checks.items("run", null, 10), "the run was discarded")
        assertEquals("NO_CHAPTERS", pending().getValue(a).first)
        assertEquals(1, errors.count())
    }

    @Test
    fun `any update of the chapter list removes the error, an update without the list keeps it`() {
        val a = add("a")
        run("run")

        fun failed() {
            time += 10
            fail(a, "TIMEOUT")
            assertEquals(1, errors.count())
            time += 10
        }
        failed()
        val entry = checkNotNull(library.entryById(a))
        // Only the details were read: the list keeps the time it had.
        val details = snapshot("a", title = "Outro").copy(chaptersObtainedAt = entry.snapshot.chaptersObtainedAt)
        assertTrue(library.updateSnapshot(entry.identity, entry.membershipRevision, details))
        assertEquals(1, errors.count())
        // A refresh of another membership of the work writes nothing.
        assertFalse(library.updateSnapshot(entry.identity, "another", snapshot("a")))
        assertEquals(1, errors.count())

        var revision = events.revision()
        assertTrue(library.updateSnapshot(entry.identity, entry.membershipRevision, snapshot("a")))
        assertEquals(0, errors.count(), "a success without a new chapter")
        assertTrue(events.revision() > revision)

        failed()
        assertTrue(library.updateSnapshot(entry.identity, entry.membershipRevision, snapshot("a", chapters = 2)))
        assertEquals(0, errors.count(), "a success with a new chapter")

        failed()
        library.migrate(a, checkNotNull(library.entryById(a)).bindingRevision, snapshot("b"), "fixture-a")
        assertEquals(0, errors.count(), "a migration")

        failed()
        revision = events.revision()
        library.removeById(a)
        assertEquals(0, errors.count(), "a removal")
        assertTrue(events.revision() > revision)
    }

    @Test
    fun `a wait is no error, keeps an earlier one and settles only with its own verification`() {
        val a = add("a")
        val b = add("b")
        run("run")
        fail(a, "TIMEOUT")
        val before = pending()
        checks.finish("run", CheckRunState.COMPLETED, time)
        time += 10
        run("waiting")
        wait(a, "first", "waiting")
        wait(b, "first", "waiting")
        assertEquals(before, pending())
        assertEquals(1, errors.count())
        assertEquals(setOf("first"), errors.waitingInterventions())

        // Another run meets another verification for one of them: the first one no longer decides about it.
        checks.finish("waiting", CheckRunState.COMPLETED, time)
        run("next")
        wait(b, "second", "next")
        time += 10
        assertEquals(setOf(a, b), errors.endWaiting("first", "VERIFICATION_EXPIRED", time))
        assertEquals(mapOf(a to Triple("VERIFICATION_EXPIRED", null, time)), pending())
        // Each run still learns how its own verification ended.
        assertEquals(CheckOutcome.FAILED to "VERIFICATION_EXPIRED", outcome("waiting", b))
        assertEquals(CheckOutcome.SKIPPED to "INTERVENTION_REQUIRED", outcome("next", b))

        assertTrue(errors.endWaiting("second", null, time).isEmpty())
        assertEquals(setOf(a), pending().keys)
        assertEquals(CheckOutcome.SKIPPED to "INTERVENTION_REQUIRED", outcome("next", b))
        assertTrue(errors.waitingInterventions().isEmpty())
        assertTrue(errors.endWaiting("second", "VERIFICATION_EXPIRED", time).isEmpty())
    }

    @Test
    fun `a success while a work waits removes the wait, and its run still learns how the verification ended`() {
        val a = add("a")
        run("run")
        time += 10
        wait(a, "verification")
        time += 10
        val entry = checkNotNull(library.entryById(a))
        assertTrue(library.updateSnapshot(entry.identity, entry.membershipRevision, snapshot("a")))
        errors.endWaiting("verification", "VERIFICATION_EXPIRED", time)
        assertEquals(0, errors.count())
        assertEquals(CheckOutcome.FAILED to "VERIFICATION_EXPIRED", outcome("run", a))
    }

    @Test
    fun `clearing keeps the wait of a work and the failures newer than the list`() {
        val a = add("a")
        val b = add("b")
        val c = add("c")
        run("run")
        listOf(a, b).forEach { fail(it, "TIMEOUT") }
        wait(b, "verification")
        val asOf = time
        time += 10
        fail(c, "TIMEOUT")
        assertEquals(2, errors.clear(listOf(a, b, c), asOf))
        assertEquals(setOf(c), pending().keys)
        assertEquals(setOf("verification"), errors.waitingInterventions())
        errors.endWaiting("verification", "VERIFICATION_CANCELLED", time)
        assertEquals("VERIFICATION_CANCELLED", pending().getValue(b).first)
        fail(a, "TIMEOUT")
        assertTrue(a in pending(), "a cleared work that fails again comes back")
    }

    @Test
    fun `every end of a verification except its resolution fails the work and its run item`() {
        service
        run("run")
        val reasons =
            listOf(
                "EXPIRED" to "EXPIRED",
                "CANCELLED" to "CANCELLED",
                "CANCELLED" to "NO_LONGER_NEEDED",
                "CANCELLED" to "SERVER_BLOCKED",
                "BROWSER_LOST" to "BROWSER_LOST",
                "BROWSER_LOST" to "BROWSER_FAILED",
                "BROWSER_LOST" to "RUNNER_STOPPED",
            )
        val works = reasons.associate { (_, reason) -> reason to add(reason) }
        works.forEach { (reason, id) -> wait(id, "int-$reason") }
        live = reasons.map { (_, reason) -> intervention("int-$reason", "WAITING_FOR_HUMAN") }
        service.reconcile()
        assertEquals(0, errors.count(), "every verification is still open")

        time += 50
        reasons.forEach { (state, reason) -> repositories.saveIntervention(intervention("int-$reason", state, reason, 2)) }
        live = emptyList()
        service.reconcile()
        works.forEach { (reason, id) ->
            assertEquals(Triple("VERIFICATION_$reason", null, time), pending().getValue(id))
            assertEquals(CheckOutcome.FAILED to "VERIFICATION_$reason", outcome("run", id))
            assertTrue(log.lines.any { "library=$id code=VERIFICATION_$reason" in it }, log.lines.toString())
        }
        assertEquals(reasons.size to 0, checks.running()?.counts?.let { it.failed to it.skipped })
    }

    @Test
    fun `a resolved verification leaves the work skipped, with only the error it already had`() {
        val a = add("a")
        val b = add("b")
        service
        run("run")
        fail(a, "TIMEOUT")
        wait(a, "solved")
        wait(b, "delivered")
        repositories.saveIntervention(intervention("solved", "RESOLVED", "RESOLVED"))
        // The site still refuses the server, but a solver delivers its pages: the work can be checked again.
        repositories.saveIntervention(intervention("delivered", "RESOLVED", "PAGES_DELIVERED"))
        service.reconcile()
        assertEquals(setOf(a), pending().keys)
        assertEquals("TIMEOUT", pending().getValue(a).first)
        assertEquals(CheckOutcome.SKIPPED to "INTERVENTION_REQUIRED", outcome("run", b))
        assertTrue(errors.waitingInterventions().isEmpty())
    }

    @Test
    fun `a verification lost with its runner or its source revision ends as stopped, even after its run is gone`() {
        val a = add("a")
        val b = add("b")
        val c = add("c")
        service
        run("run")
        wait(a, "never-recorded")
        wait(b, "replaced")
        wait(c, "open")
        repositories.saveIntervention(intervention("replaced", "WAITING_FOR_HUMAN"))
        repositories.saveIntervention(intervention("open", "WAITING_FOR_HUMAN", sourceRevision = null))
        checks.finish("run", CheckRunState.COMPLETED, time)
        discardOlderRuns()
        assertNull(checks.items("run", null, 10))
        // The source was updated while its verification waited, so the queue never records its end.
        fixture.write {
            SourceInstallationsTable.update({ SourceInstallationsTable.sourceId eq "source" }) { it[revision] = "fixture-b" }
        }
        service.reconcile()
        assertEquals("VERIFICATION_RUNNER_STOPPED", pending().getValue(a).first)
        assertEquals("VERIFICATION_RUNNER_STOPPED", pending().getValue(b).first)
        assertFalse(c in pending(), "the queue settles this one")

        // After a restart the queue names the end of the generation that held it.
        sources.refreshState()
        service.reconcile()
        assertEquals("VERIFICATION_RUNNER_STOPPED", pending().getValue(c).first)
    }

    @Test
    fun `a work without a linked source is listed but stays out of a retry`() {
        val a = add("a")
        service
        run("run")
        fail(a, "TIMEOUT")
        checks.finish("run", CheckRunState.COMPLETED, time)
        assertTrue(errors.pending().single().retryable)
        fixture.write {
            ServerLibraryEntriesTable.update({ ServerLibraryEntriesTable.libraryId eq a }) {
                it[sourceId] = null
                it[mangaId] = null
            }
        }
        val work =
            service
                .page(UpdateErrorFilter(), null, 10)
                .items
                .single()
                .error
        assertEquals("unknown" to false, work.work.sourceId to work.retryable)
        listOf(null, a).forEach { libraryId ->
            val refused = assertThrows<AutomationFailure> { service.retry(UpdateErrorFilter(), libraryId) }
            assertEquals(AutomationFailure.NOTHING_TO_RETRY, refused.code)
        }
    }

    @Test
    fun `the page groups every match by reason and status, pages them by title and counts what NSFW hides`() {
        service
        run("run")
        val works = listOf("É", "b", "a", "D", "c").associateWith { add(it, it) }
        listOf("É", "a", "D").forEach { fail(works.getValue(it), "HTTP_ERROR", 404) }
        fail(works.getValue("b"), "HTTP_ERROR", 503)
        time += 5
        fail(works.getValue("c"), "VERIFICATION_EXPIRED")
        val all = service.page(UpdateErrorFilter(), null, 2)
        assertEquals(
            listOf(
                UpdateErrorGroup("HTTP_ERROR", 404, 3),
                UpdateErrorGroup("HTTP_ERROR", 503, 1),
                UpdateErrorGroup("VERIFICATION_EXPIRED", null, 1),
            ),
            all.groups,
        )
        assertEquals(Triple(5, 0, time), Triple(all.total, all.hiddenNsfw, all.asOf))
        val titles = mutableListOf<String>()
        var next: String? = null
        do {
            val page = service.page(UpdateErrorFilter(), next, 2)
            titles += page.items.map { it.error.work.title }
            next = page.next
        } while (next != null)
        assertEquals(listOf("a", "D", "É", "b", "c"), titles)
        assertThrows<IllegalArgumentException> { service.page(UpdateErrorFilter(), "bm90IGEgY3Vyc29y", 2) }

        assertTrue(library.classify(works.getValue("a"), checkNotNull(library.entryById(works.getValue("a"))).nsfw, WorkNsfw.YES))
        val hidden = service.page(UpdateErrorFilter(hideNsfw = true), null, 10)
        assertEquals(4 to 1, hidden.total to hidden.hiddenNsfw)
        assertEquals(2, hidden.groups.first().count)
        assertEquals(5, service.count())

        // The cleanup of the list follows the filters.
        assertEquals(4, service.clear(UpdateErrorFilter(hideNsfw = true), hidden.asOf))
        assertEquals(setOf(works.getValue("a")), pending().keys)
    }
}
