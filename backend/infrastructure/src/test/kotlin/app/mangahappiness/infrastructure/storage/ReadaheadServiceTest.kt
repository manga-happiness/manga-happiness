package app.mangahappiness.infrastructure.storage

import app.mangahappiness.application.QueueFailure
import app.mangahappiness.application.SourceRuntime
import app.mangahappiness.application.models.ReadaheadWatch
import app.mangahappiness.application.models.ReaderOrigin
import app.mangahappiness.application.models.Reading
import app.mangahappiness.application.models.RuntimeState
import app.mangahappiness.application.services.DownloadService
import app.mangahappiness.application.services.ReadaheadService
import app.mangahappiness.application.services.SourceService
import app.mangahappiness.application.stores.CategoryStore
import app.mangahappiness.application.stores.LibraryAutomationStore
import app.mangahappiness.application.stores.ReadingProgressStore
import app.mangahappiness.application.stores.UserStore
import app.mangahappiness.domain.models.catalog.CatalogSnapshot
import app.mangahappiness.domain.models.catalog.Chapter
import app.mangahappiness.domain.models.catalog.Manga
import app.mangahappiness.domain.models.catalog.MangaDetails
import app.mangahappiness.domain.models.download.JobOrigin
import app.mangahappiness.domain.models.download.JobStatus
import app.mangahappiness.domain.models.library.CategoryRule
import app.mangahappiness.domain.models.library.CategoryUse
import app.mangahappiness.domain.models.library.ReadaheadSettings
import app.mangahappiness.domain.models.progress.ChapterIdentity
import app.mangahappiness.domain.models.source.SourceDescriptor
import app.mangahappiness.domain.models.source.SourceReference
import app.mangahappiness.domain.models.source.lifecycle.SourceLifecycleOperation
import app.mangahappiness.domain.models.source.lifecycle.SourceOperationKind
import app.mangahappiness.domain.models.source.lifecycle.SourceOperationPhase
import app.mangahappiness.domain.models.user.User
import app.mangahappiness.domain.models.user.UserRole
import app.mangahappiness.domain.models.user.Username
import app.mangahappiness.infrastructure.storage.exposed.tables.ServerLibraryEntriesTable
import org.jetbrains.exposed.v1.core.eq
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
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors

@WithPersistence
class ReadaheadServiceTest {
    @TempDir lateinit var directory: Path

    @Test
    fun openingFiresOnceAndReopeningResumesPastThreshold() {
        val context = Context()
        context.open()
        context.position(8)
        context.position(9, UserRole.READER)
        assertTrue(context.chapters().isEmpty())
        context.position(9)
        assertEquals(listOf("51v2", "52"), context.chapters())
        context.repositories.jobs().forEach { job ->
            assertTrue(context.repositories.updateJob(job.copy(status = JobStatus.CANCELLED)))
        }
        context.position(29)
        assertTrue(context.chapters().isEmpty())
        context.open()
        context.position(24)
        assertEquals(listOf("51v2", "52"), context.chapters())
    }

    @Test
    fun streamedPagesOpenAWatchOnceAndCountAsPositions() {
        val context = Context()
        // A reader's stream never downloads, and the first page of a curator's stream opens the watch.
        context.service.onStreamPage(context.user, UserRole.READER, identity("50"), 40, 20, 60_000)
        assertTrue(context.chapters().isEmpty())
        context.service.onStreamPage(context.user, UserRole.CURATOR, identity("50"), 40, 0, 60_000)
        context.service.onStreamPage(context.user, UserRole.CURATOR, identity("50"), 40, 8, 60_000)
        assertTrue(context.chapters().isEmpty())
        context.service.onStreamPage(context.user, UserRole.CURATOR, identity("50"), 40, 9, 60_000)
        assertEquals(listOf("51v2", "52"), context.chapters())
        context.repositories.jobs().forEach { job ->
            assertTrue(context.repositories.updateJob(job.copy(status = JobStatus.CANCELLED)))
        }
        // Later pages of the same opening never fire again.
        context.service.onStreamPage(context.user, UserRole.CURATOR, identity("50"), 40, 30, 60_000)
        assertTrue(context.chapters().isEmpty())
    }

    @Test
    fun aStreamedChapterAlreadyReadNeverTriggers() {
        val context = Context()
        context.progress.markRead(context.user, listOf(identity("50")))
        context.service.onStreamPage(context.user, UserRole.CURATOR, identity("50"), 40, 25, 60_000)
        assertTrue(context.chapters().isEmpty())
    }

    @Test
    fun readMarksGateTheOpeningAndAllCandidateVariants() {
        val context = Context()
        context.progress.markRead(context.user, listOf(identity("50")))
        context.open()
        context.position(25)
        assertTrue(context.chapters().isEmpty())

        context.progress.markUnread(context.user, listOf(identity("50")))
        context.open()
        context.progress.markRead(context.user, listOf(identity("50"), identity("51")))
        context.position(9)
        assertEquals(listOf("52"), context.chapters())
        context.service.saveSettings(ReadaheadSettings(skipRead = false))
        context.progress.markUnread(context.user, listOf(identity("50")))
        context.open()
        context.position(9)
        assertEquals(listOf("51v2", "52"), context.chapters())
    }

    @Test
    fun settingsAndCategoriesGateOnlineReadingAndRequireLibraryMembership() {
        val context = Context()
        assertEquals(ReadaheadSettings(), context.service.settings())
        context.open(origin = ReaderOrigin.ONLINE)
        context.position(39)
        assertTrue(context.chapters().isEmpty())
        context.service.saveSettings(ReadaheadSettings(0, true, false))
        assertEquals(ReadaheadSettings(0, true, false), context.service.settings())
        context.position(39)
        assertTrue(context.chapters().isEmpty())

        context.service.saveSettings(ReadaheadSettings(includeOnline = true))
        val category = context.categories.create("Paused")
        context.categories.assign(context.libraryId, setOf(category.id))
        context.categories.saveRule(CategoryUse.READAHEAD.key, CategoryRule(exclude = setOf(category.id)))
        context.position(39)
        assertTrue(context.chapters().isEmpty())
        context.categories.remove(category.id)
        assertEquals(CategoryRule(), context.categories.rule(CategoryUse.READAHEAD.key))
        context.position(39)
        assertEquals(listOf("51v2", "52"), context.chapters())

        val outside = Context(inLibrary = false)
        outside.service.saveSettings(ReadaheadSettings(includeOnline = true))
        outside.open(origin = ReaderOrigin.ONLINE)
        outside.position(39)
        assertTrue(outside.chapters().isEmpty())
    }

    @Test
    fun downloadedAndActiveJobsAreSkippedWhileFailedAndCancelledJobsAreAdmitted() {
        val context = Context()
        val (finished, active) = context.jobs.submitLibrary(context.libraryId, 1, listOf("51v2", "52"))
        assertTrue(context.repositories.updateJob(finished.copy(status = JobStatus.COMPLETED)))
        context.repositories.downloadedBy(checkNotNull(context.repositories.job(finished.id)))
        val saved = checkNotNull(context.repositories.downloaded(finished.id))
        context.open()
        context.position(9)
        assertTrue(context.chapters().isEmpty())

        assertTrue(context.repositories.updateJob(active.copy(status = JobStatus.FAILED)))
        context.open()
        context.position(9)
        assertEquals(listOf("52"), context.chapters())
        val admitted = context.repositories.unfinished().single()
        assertTrue(context.repositories.updateJob(admitted.copy(status = JobStatus.CANCELLED)))
        context.open()
        context.position(9)
        assertEquals(listOf("52"), context.chapters())
        assertEquals(saved, context.repositories.downloaded(finished.id))
    }

    @Test
    fun batchIsRefusedDuringLibraryRemovalOrSourceUpdate() {
        val context = Context()
        context.removalPending(true)
        context.open()
        assertEquals("LIBRARY_REMOVAL_PENDING", assertThrows<QueueFailure> { context.position(9) }.code)
        assertTrue(context.chapters().isEmpty())
        context.removalPending(false)
        assertTrue(
            SourceRepositories(context.fixture).beginOperation(
                SourceLifecycleOperation(
                    "update",
                    "toon",
                    SourceOperationKind.UPDATE,
                    SourceOperationPhase.PREPARING,
                    "fixture-a",
                    null,
                    null,
                    null,
                    null,
                    1,
                    1,
                ),
            ),
        )
        context.open()
        assertEquals("SOURCE_UPDATE_IN_PROGRESS", assertThrows<QueueFailure> { context.position(9) }.code)
        assertTrue(context.chapters().isEmpty())
    }

    @Test
    fun aWorkOfAnotherSourceRevisionIsReadAgainWithoutDelayingTheReader() {
        val context = Context(revision = "old-revision")
        context.open()
        context.position(9)
        assertTrue(context.chapters().isEmpty())
        assertEquals(0, context.queries)

        context.later.single().invoke()
        assertEquals(listOf("51v2", "52"), context.chapters())
        assertEquals(1, context.queries)
        assertTrue(context.repositories.unfinished().all { it.sourceRevision == "fixture-a" })

        // Read again once, the next opening admits at once.
        context.repositories.jobs().forEach { job ->
            assertTrue(context.repositories.updateJob(job.copy(status = JobStatus.CANCELLED)))
        }
        context.open()
        context.position(9)
        assertEquals(listOf("51v2", "52"), context.chapters())
        assertEquals(1, context.later.size)
        assertEquals(1, context.queries)
    }

    @Test
    fun concurrentCuratorsAdmitOnlyOneJobPerChapter() {
        val context = Context()
        val other = context.user("bia")
        context.open()
        context.open(user = other)
        val start = CountDownLatch(1)
        Executors.newFixedThreadPool(2).use { executor ->
            val futures =
                listOf(context.user, other).map { user ->
                    executor.submit {
                        start.await()
                        context.service.onPosition(user, UserRole.CURATOR, identity("50"), 9)
                    }
                }
            start.countDown()
            futures.forEach { it.get() }
        }
        assertEquals(listOf("51v2", "52"), context.chapters())
    }

    @Test
    fun reopeningReplacesAnOpeningAndOnlyOneClaimWinsBeforeExpiry() {
        var time = 0L
        val watches = MemoryReadaheadWatchStore(now = { time })
        val chapter = identity("50")
        val watch = ReadaheadWatch(40, ReaderOrigin.DOWNLOADED, false)
        watches.open("ana", chapter, watch, 100)
        val original = checkNotNull(watches.watch("ana", chapter))
        watches.open("ana", chapter, watch, 100)
        assertFalse(watches.claim("ana", chapter, original))
        val latest = checkNotNull(watches.watch("ana", chapter))
        val start = CountDownLatch(1)
        Executors.newFixedThreadPool(2).use { executor ->
            val attempts =
                List(2) {
                    executor.submit<Boolean> {
                        start.await()
                        watches.claim("ana", chapter, latest)
                    }
                }
            start.countDown()
            assertEquals(1, attempts.count { it.get() })
        }
        assertTrue(checkNotNull(watches.watch("ana", chapter)).fired)
        time = 100
        assertNull(watches.watch("ana", chapter))
    }

    private fun identity(chapterId: String) = ChapterIdentity("toon", "42", chapterId)

    private inner class Context(
        inLibrary: Boolean = true,
        revision: String = "fixture-a",
    ) {
        val later = mutableListOf<() -> Unit>()
        var queries = 0
        private val details =
            MangaDetails(
                Manga(SourceReference("toon", "42", "{}"), "Work"),
                listOf(chapter("53"), chapter("52"), chapter("51v2", "51"), chapter("51"), chapter("50")),
                "fixture-a",
            )
        val fixture =
            PersistenceFixture(directory.resolve(UUID.randomUUID().toString() + ".sqlite")).also { it.installFixtureSource("toon") }
        val repositories = BusinessRepositories(fixture)
        val progress = fixture.bean<ReadingProgressStore>()
        val categories = fixture.bean<CategoryStore>()
        val watches = MemoryReadaheadWatchStore()
        val library = libraryRepository(fixture)
        val user = user("ana")
        val sources =
            SourceService(
                Proxy.newProxyInstance(SourceRuntime::class.java.classLoader, arrayOf(SourceRuntime::class.java)) { _, method, _ ->
                    when (method.name) {
                        "sources" -> listOf(SourceDescriptor("toon", "Toon", "pt-br", "1.0.0", emptyMap(), "fixture-a"))
                        "state" -> RuntimeState(emptyList(), emptyList())
                        "details" -> details.also { queries++ }
                        else -> error("Unexpected runtime call: ${method.name}")
                    }
                } as SourceRuntime,
                repositories,
                MemoryTransientCatalog(),
                repositories,
                { 1 },
                library,
                repositories,
                installations = SourceRepositories(fixture),
            )
        val jobs = DownloadService(repositories, repositories, sources)
        val service =
            ReadaheadService(watches, fixture.bean<LibraryAutomationStore>(), categories, sources, progress, repositories, jobs) {
                later +=
                    it
            }
        val libraryId =
            if (inLibrary) {
                library.add(CatalogSnapshot(details.copy(sourceRevision = revision), 1)).libraryId
            } else {
                ""
            }

        fun user(name: String): String {
            val user = User(UUID.randomUUID().toString(), Username.parse(name), UserRole.CURATOR, false, 1, 1, 1)
            fixture.bean<UserStore>().create(user, "hash")
            return user.id
        }

        fun open(
            origin: ReaderOrigin = ReaderOrigin.DOWNLOADED,
            user: String = this.user,
        ) {
            service.recordOpening(Reading("reading", user, "toon", "42", "50", origin, 40), 60_000)
        }

        fun position(
            index: Int,
            role: UserRole = UserRole.CURATOR,
        ) = service.onPosition(user, role, identity("50"), index)

        fun chapters() =
            repositories
                .unfinished()
                .filter { it.origin == JobOrigin.READAHEAD }
                .map { it.chapterId }
                .sorted()

        fun removalPending(value: Boolean) {
            fixture.write {
                ServerLibraryEntriesTable.update({ ServerLibraryEntriesTable.libraryId eq libraryId }) {
                    it[removalPending] = value
                }
            }
        }

        private fun chapter(
            id: String,
            number: String = id,
        ) = Chapter(SourceReference("toon", id, "{}"), "42", "Chapter $id", number)
    }
}
