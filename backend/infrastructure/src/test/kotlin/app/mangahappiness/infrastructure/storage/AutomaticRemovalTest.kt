package app.mangahappiness.infrastructure.storage

import app.mangahappiness.application.services.AutomaticRemovalService
import app.mangahappiness.application.stores.CategoryStore
import app.mangahappiness.application.stores.LibraryAutomationStore
import app.mangahappiness.application.stores.ReadingProgressStore
import app.mangahappiness.application.stores.UserStore
import app.mangahappiness.domain.models.catalog.CatalogSnapshot
import app.mangahappiness.domain.models.catalog.Chapter
import app.mangahappiness.domain.models.catalog.Manga
import app.mangahappiness.domain.models.catalog.MangaDetails
import app.mangahappiness.domain.models.download.DownloadJob
import app.mangahappiness.domain.models.download.DownloadSettings
import app.mangahappiness.domain.models.download.DownloadedChapter
import app.mangahappiness.domain.models.download.JobStatus
import app.mangahappiness.domain.models.library.AutomaticRemovalSettings
import app.mangahappiness.domain.models.library.CategoryRule
import app.mangahappiness.domain.models.library.CategoryUse
import app.mangahappiness.domain.models.library.RemovalMode
import app.mangahappiness.domain.models.progress.ChapterIdentity
import app.mangahappiness.domain.models.progress.ProgressChange
import app.mangahappiness.domain.models.source.SourceReference
import app.mangahappiness.domain.models.user.User
import app.mangahappiness.domain.models.user.UserRole
import app.mangahappiness.domain.models.user.Username
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList

@WithPersistence
class AutomaticRemovalTest {
    @TempDir lateinit var directory: Path
    private var time = 1_000L
    private val manga = Manga(SourceReference("toon", "42", """{"id":"42"}"""), "Obra")

    private fun chapter(number: Int) =
        Chapter(SourceReference("toon", "c$number", """{"id":"c$number"}"""), manga.reference.id, "Capítulo $number", "$number")

    private fun id(number: Int) = ChapterIdentity("toon", "42", "c$number")

    private inner class Context {
        val database = PersistenceFixture(directory.resolve("removal-${UUID.randomUUID()}.sqlite")).also { it.installFixtureSource("toon") }
        val repositories = BusinessRepositories(database)
        val library = libraryRepository(database)
        val store = database.bean<LibraryAutomationStore>()
        val progress = database.bean<ReadingProgressStore>()
        val categories = database.bean<CategoryStore>()
        val users = database.bean<UserStore>()
        val removed = CopyOnWriteArrayList<String>()
        val removal =
            AutomaticRemovalService(store, library, progress, repositories, repositories, categories, ::remove, { time })
        val libraryId = library.add(CatalogSnapshot(MangaDetails(manga, (3 downTo 1).map(::chapter), "fixture-a"), time)).libraryId
        val ana = user("ana")
        val bia = user("bia")

        init {
            (1..3).forEach { downloaded(it) }
        }

        /** Records the removal and deletes the downloaded chapter, as the storage does. */
        fun remove(chapter: DownloadedChapter) {
            removed += chapter.id
            repositories.delete(chapter.id, chapter.relativePath)
        }

        fun user(name: String): String {
            val user = User(UUID.randomUUID().toString(), Username.parse(name), UserRole.READER, false, 1, 1, 1)
            users.create(user, "hash")
            return user.id
        }

        fun downloaded(number: Int): DownloadJob {
            val job =
                repositories.submit(
                    DownloadJob(
                        "job-c$number",
                        "toon",
                        "42",
                        "c$number",
                        "Obra",
                        "Capítulo $number",
                        SourceReference("toon", "c$number", """{"id":"c$number"}"""),
                        DownloadSettings().outputOptions(),
                        createdAt = time,
                        updatedAt = time,
                        sourceRevision = "fixture-a",
                        libraryId = libraryId,
                    ),
                )
            repositories.updateJob(job.copy(status = JobStatus.COMPLETED))
            return checkNotNull(repositories.job(job.id)).also { repositories.downloadedBy(it) }
        }

        fun read(
            user: String,
            number: Int,
        ) {
            progress.save(user, id(number), ProgressChange.Complete, progress.chapter(user, id(number))?.revision ?: 0)
        }

        fun settings(value: AutomaticRemovalSettings) = removal.saveSettings(value)
    }

    @Test
    fun `defaults remove nothing and a manual mark removes only with its option`() {
        val context = Context()
        assertEquals(AutomaticRemovalSettings(), context.removal.settings())
        context.removal.markedRead(context.ana, listOf(id(1)))
        assertTrue(context.removed.isEmpty())

        context.settings(AutomaticRemovalSettings(afterMarkedRead = true))
        context.removal.markedRead(context.bia, listOf(id(1)))
        assertEquals(listOf("job-c1"), context.removed.toList())
    }

    @Test
    fun `tracker marks remove only when allowed`() {
        val context = Context()
        context.settings(AutomaticRemovalSettings(afterMarkedRead = true))
        context.removal.markedRead(context.ana, listOf(id(2)), fromTracker = true)
        assertTrue(context.removed.isEmpty())
        context.settings(AutomaticRemovalSettings(afterMarkedRead = true, trackerMayRemove = true))
        context.removal.markedRead(context.ana, listOf(id(2)), fromTracker = true)
        assertEquals(listOf("job-c2"), context.removed.toList())
    }

    @Test
    fun `reading removes the chapter at the offset when the reader closes`() {
        val context = Context()
        context.settings(AutomaticRemovalSettings(afterReading = RemovalMode.USERS, users = listOf(context.ana)))
        context.read(context.ana, 2)
        context.removal.completed(context.ana, id(2))
        assertTrue(context.removed.isEmpty())
        context.removal.readingClosed(context.ana)
        assertEquals(listOf("job-c2"), context.removed.toList())

        // "Penúltimo capítulo lido": finishing chapter 2 makes chapter 1 the candidate.
        context.settings(AutomaticRemovalSettings(afterReading = RemovalMode.USERS, offset = 1, users = listOf(context.ana)))
        context.read(context.ana, 1)
        context.removal.completed(context.ana, id(2))
        context.removal.readingClosed(context.ana)
        assertEquals(listOf("job-c2", "job-c1"), context.removed.toList())
    }

    @Test
    fun `every listed user must have read the candidate`() {
        val context = Context()
        context.settings(AutomaticRemovalSettings(afterReading = RemovalMode.USERS, users = listOf(context.ana, context.bia)))
        val caio = context.user("caio")
        context.read(caio, 2)
        context.removal.completed(caio, id(2))
        context.removal.readingClosed(caio)
        assertTrue(context.removed.isEmpty())

        context.read(context.ana, 2)
        context.removal.completed(context.ana, id(2))
        context.removal.readingClosed(context.ana)
        assertTrue(context.removed.isEmpty())

        context.read(context.bia, 2)
        context.removal.completed(context.bia, id(2))
        context.removal.readingClosed(context.bia)
        assertEquals(listOf("job-c2"), context.removed.toList())
    }

    @Test
    fun `going back to the candidate cancels it and idle readings run their removals`() {
        val context = Context()
        context.settings(AutomaticRemovalSettings(afterReading = RemovalMode.USERS, users = listOf(context.ana)))
        context.read(context.ana, 2)
        context.removal.completed(context.ana, id(2))
        context.removal.opened(context.ana, id(2))
        context.removal.readingClosed(context.ana)
        assertTrue(context.removed.isEmpty())

        context.removal.completed(context.ana, id(2))
        time += 29 * 60_000L
        context.removal.tick()
        assertTrue(context.removed.isEmpty())
        time += 2 * 60_000L
        context.removal.tick()
        assertEquals(listOf("job-c2"), context.removed.toList())
    }

    @Test
    fun `streamed pages delay pending removals and a page of the candidate cancels it`() {
        val context = Context()
        context.settings(AutomaticRemovalSettings(afterReading = RemovalMode.USERS, offset = 1, users = listOf(context.ana)))
        context.read(context.ana, 1)
        context.removal.completed(context.ana, id(2))
        // The client keeps streaming chapter 3 for 40 minutes: chapter 1 waits for 30 idle minutes.
        repeat(4) {
            time += 10 * 60_000L
            context.removal.streamed(context.ana, id(3))
            context.removal.tick()
        }
        assertTrue(context.removed.isEmpty())
        time += 31 * 60_000L
        context.removal.tick()
        assertEquals(listOf("job-c1"), context.removed.toList())

        // A page of the candidate cancels its pending removal.
        context.settings(AutomaticRemovalSettings(afterReading = RemovalMode.USERS, users = listOf(context.ana)))
        context.read(context.ana, 2)
        context.removal.completed(context.ana, id(2))
        context.removal.streamed(context.ana, id(2))
        time += 31 * 60_000L
        context.removal.tick()
        assertEquals(listOf("job-c1"), context.removed.toList())
    }

    @Test
    fun `protected categories, unavailable chapters and active jobs keep their files`() {
        val context = Context()
        context.settings(AutomaticRemovalSettings(afterMarkedRead = true))
        val collection = context.categories.create("Coleção")
        context.categories.assign(context.libraryId, setOf(collection.id))
        context.categories.saveRule(CategoryUse.REMOVAL.key, CategoryRule(exclude = setOf(collection.id)))
        context.removal.markedRead(context.ana, listOf(id(1)))
        assertTrue(context.removed.isEmpty())
        context.categories.saveRule(CategoryUse.REMOVAL.key, CategoryRule.ALL)

        // The source no longer lists chapter 1.
        val entry = checkNotNull(context.library.entryById(context.libraryId))
        context.library.updateSnapshot(
            entry.identity,
            entry.membershipRevision,
            CatalogSnapshot(MangaDetails(manga, listOf(chapter(3), chapter(2)), "fixture-a"), time),
        )
        context.removal.markedRead(context.ana, listOf(id(1)))
        assertTrue(context.removed.isEmpty())
        context.settings(AutomaticRemovalSettings(afterMarkedRead = true, removeUnavailable = true))
        context.removal.markedRead(context.ana, listOf(id(1)))
        assertEquals(listOf("job-c1"), context.removed.toList())

        context.repositories.submit(
            checkNotNull(context.repositories.job("job-c3")).copy(id = "job-c3-again", status = JobStatus.QUEUED),
        )
        context.removal.markedRead(context.ana, listOf(id(3)))
        assertEquals(listOf("job-c1"), context.removed.toList())
    }

    @Test
    fun `the user list follows account removals`() {
        val context = Context()
        context.settings(AutomaticRemovalSettings(afterReading = RemovalMode.USERS, users = listOf(context.ana, context.bia)))
        context.users.remove(context.bia) { _, _ -> }
        context.removal.userRemoved()
        assertEquals(listOf(context.ana), context.removal.settings().users)
        assertEquals(RemovalMode.USERS, context.removal.settings().afterReading)

        context.users.remove(context.ana) { _, _ -> }
        context.removal.userRemoved()
        val off = context.removal.settings()
        assertEquals(RemovalMode.DISABLED, off.afterReading)
        assertEquals(AutomaticRemovalSettings.USER_LIST_EMPTY, off.disabledReason)
        assertTrue(off.users.isEmpty())
        assertNull(AutomaticRemovalSettings(afterReading = RemovalMode.DISABLED).disabledReason)
    }

    @Test
    fun `a removal deletes the downloaded chapter of the chapter key and opening any version cancels a pending one`() {
        val context = Context()
        val entry = checkNotNull(context.library.entryById(context.libraryId))
        // The source changed the ID of chapter 2; `job-c2` downloaded the previous version.
        val renamed = Chapter(SourceReference("toon", "obra/c2", """{"id":"obra/c2"}"""), manga.reference.id, "Capítulo 2", "2")
        val changed = CatalogSnapshot(MangaDetails(manga, listOf(chapter(3), renamed, chapter(1)), "fixture-a"), time)
        assertTrue(context.library.refreshSnapshot(entry.identity, entry.membershipRevision, changed).published)
        val current = ChapterIdentity("toon", "42", "obra/c2")
        val job =
            context.repositories.submit(
                DownloadJob(
                    "job-renamed",
                    "toon",
                    "42",
                    "obra/c2",
                    "Obra",
                    "Capítulo 2",
                    renamed.reference,
                    DownloadSettings().outputOptions(),
                    createdAt = time,
                    updatedAt = time,
                    sourceRevision = "fixture-a",
                ),
            )
        context.repositories.updateJob(job.copy(status = JobStatus.COMPLETED))
        // Downloading the current version replaced the downloaded chapter of the previous one.
        assertEquals("job-c2", context.repositories.downloadedBy(checkNotNull(context.repositories.job(job.id))).let { "job-c2" })
        assertNull(context.repositories.downloaded("job-c2"))

        // A reading left the current version pending; opening the previous version cancels it.
        context.store.addPendingRemoval(context.ana, current, time)
        context.store.cancelPendingRemoval(context.ana, id(2))
        assertTrue(context.store.takePendingRemovals(context.ana).isEmpty())

        context.settings(AutomaticRemovalSettings(afterMarkedRead = true))
        context.removal.markedRead(context.ana, listOf(current))
        assertEquals(setOf("job-renamed"), context.removed.toSet())
        assertNull(context.repositories.downloaded("job-renamed"))
        assertNotNull(context.repositories.downloaded("job-c1"))
    }
}
