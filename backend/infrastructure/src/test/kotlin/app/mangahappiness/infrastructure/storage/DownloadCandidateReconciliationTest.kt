package app.mangahappiness.infrastructure.storage

import app.mangahappiness.application.models.ChapterVerification
import app.mangahappiness.application.models.CopyState
import app.mangahappiness.application.models.OutputImage
import app.mangahappiness.application.models.ReaderImageContent
import app.mangahappiness.application.services.DownloadCandidateReconciliationService
import app.mangahappiness.application.stores.ChapterOutputReader
import app.mangahappiness.application.stores.DownloadCandidateStore
import app.mangahappiness.application.stores.DownloadedChapterStore
import app.mangahappiness.application.stores.OutputRemovalStore
import app.mangahappiness.domain.models.download.DownloadCandidate
import app.mangahappiness.domain.models.download.DownloadedChapter
import app.mangahappiness.infrastructure.storage.exposed.BusinessPersistence
import app.mangahappiness.infrastructure.storage.exposed.adapters.DownloadedChapterRecords
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path

@WithPersistence
class DownloadCandidateReconciliationTest {
    @TempDir lateinit var directory: Path

    private val root by lazy { directory.resolve("downloads") }
    private val outputs by lazy { DownloadedOutputs(root) }
    private val fixture by lazy { PersistenceFixture(directory.resolve("business.sqlite")) }
    private val store by lazy { fixture.bean<DownloadedChapterStore>() }
    private val removals by lazy { fixture.bean<OutputRemovalStore>() }
    private val candidates by lazy { fixture.bean<DownloadCandidateStore>() }

    private fun reconciliation(reader: ChapterOutputReader = LocalChapterOutputReader(root)) =
        DownloadCandidateReconciliationService(candidates, reader)

    /** A migrated candidate of the chapter `chapter-1` outside the library, recorded at [path]. */
    private fun candidate(
        id: String,
        path: String,
        createdAt: Long,
        chapterId: String = "chapter-1",
    ) = fixture.write {
        DownloadedChapterRecords.insertCandidate(
            DownloadCandidate(
                DownloadedOutputs.chapter(id, "", chapterId, cbz = path.endsWith(".cbz"), createdAt = createdAt),
                path,
                createdAt,
                createdAt,
            ),
        )
    }

    private fun relative(id: String) = "library/manga-work-12345678/chapter-c-$id"

    @Test
    fun `a chapter with one copy is registered without reading its files`() {
        candidate("only", "/srv/library/manga-archive/downloads/${relative("only")}", 5)
        assertEquals(1, reconciliation().run())
        val registered = store.downloaded("only")!!
        assertEquals(relative("only"), registered.relativePath)
        assertEquals(5, registered.createdAt)
        assertFalse(candidates.hasCandidates())
        assertEquals(emptyList<Any>(), removals.removals())
    }

    @Test
    fun `every copy valid keeps the newest and records only the older ones for removal`() {
        outputs.write("old", relative = relative("old"))
        outputs.write("new", relative = relative("new"))
        candidate("old", """C:\dados\library\manga-x\downloads\library\manga-work-12345678\chapter-c-old""", 10)
        candidate("new", "/an/older/root/${relative("new")}", 20)
        reconciliation().run()
        assertEquals(listOf("new"), store.all().map { it.id })
        assertEquals(listOf(relative("old") to "old"), removals.removals().map { it.relativePath to it.downloadId })
    }

    @Test
    fun `a broken newest copy gives way to the newest intact one, with its id and date`() {
        outputs.write("old", relative = relative("old"))
        outputs.write("new", relative = relative("new"), broken = true)
        candidate("old", "/srv/downloads/${relative("old")}", 10)
        candidate("new", "/srv/downloads/${relative("new")}", 20)
        reconciliation().run()
        val kept = store.all().single()
        assertEquals("old" to 10L, kept.id to kept.createdAt)
        assertEquals(listOf(relative("new")), removals.removals().map { it.relativePath })
    }

    @Test
    fun `without an intact copy the newest stays and the others are removed`() {
        outputs.write("old", relative = relative("old"), broken = true)
        outputs.write("new", relative = relative("new"), broken = true)
        candidate("old", "/srv/downloads/${relative("old")}", 10)
        candidate("new", "/srv/downloads/${relative("new")}", 20)
        reconciliation().run()
        assertEquals(listOf("new"), store.all().map { it.id })
        assertEquals(listOf("old"), removals.removals().map { it.downloadId })
    }

    @Test
    fun `nothing is decided while the storage is away or cannot be read`() {
        candidate("old", "/srv/downloads/${relative("old")}", 10)
        candidate("new", "/srv/downloads/${relative("new")}", 20)
        var clock = 1_000L
        val real = LocalChapterOutputReader(root)
        var failing = false
        val reader =
            object : ChapterOutputReader by real {
                override fun inspect(chapter: DownloadedChapter) = if (failing) CopyState.UNAVAILABLE else real.inspect(chapter)
            }
        val service = DownloadCandidateReconciliationService(candidates, reader, now = { clock })
        // The most recent copy is readable from the start, before any choice.
        assertEquals(1, service.register())
        assertEquals(listOf("new"), store.all().map { it.id })
        assertEquals(0, service.register())
        // The volume is not mounted: there is no library at all.
        assertEquals(0, service.run())
        // Mounted, with neither copy in it.
        java.nio.file.Files
            .createDirectories(root.resolve("library"))
        clock += 60_000
        assertEquals(0, service.run())
        outputs.write("old", relative = relative("old"))
        outputs.write("new", relative = relative("new"), broken = true)
        failing = true
        clock += 60_000
        assertEquals(0, service.run())
        assertTrue(candidates.hasCandidates())
        assertEquals(emptyList<Any>(), removals.removals())
        failing = false
        // Tried again only after a while.
        assertEquals(0, service.run())
        clock += 60_000
        assertEquals(1, service.run())
        assertEquals(listOf("old"), store.all().map { it.id })
        assertEquals(listOf("new"), removals.removals().map { it.downloadId })
        assertFalse(candidates.hasCandidates())
    }

    @Test
    fun `a copy outside the output layout is dropped and its files kept`() {
        outputs.write("foreign", relative = "library/manga-work-12345678/chapter-c-foreign")
        candidate("foreign", "/srv/downloads/elsewhere/chapter-c-foreign", 10)
        candidate("wrong-id", "/srv/downloads/library/manga-work-12345678/chapter-c-foreign", 11)
        reconciliation().run()
        assertNull(store.downloaded("foreign"))
        assertNull(store.downloaded("wrong-id"))
        assertFalse(candidates.hasCandidates())
        assertTrue(outputs.exists("library/manga-work-12345678/chapter-c-foreign"))
    }

    @Test
    fun `an interrupted run resumes with the chapters it did not settle`() {
        outputs.write("a-old", relative = relative("a-old"))
        outputs.write("a-new", relative = relative("a-new"))
        outputs.write("b-new", relative = relative("b-new"))
        candidate("a-old", "/d/${relative("a-old")}", 1, "chapter-a")
        candidate("a-new", "/d/${relative("a-new")}", 2, "chapter-a")
        candidate("b-old", "/d/${relative("b-old")}", 1, "chapter-b")
        candidate("b-new", "/d/${relative("b-new")}", 2, "chapter-b")
        val real = LocalChapterOutputReader(root)
        var calls = 0
        val failing =
            object : ChapterOutputReader {
                override fun images(chapter: DownloadedChapter): List<OutputImage>? = real.images(chapter)

                override fun open(
                    chapter: DownloadedChapter,
                    index: Int,
                ): ReaderImageContent? = null

                override fun verify(chapter: DownloadedChapter): ChapterVerification = real.verify(chapter)

                override fun inspect(chapter: DownloadedChapter): CopyState {
                    if (chapter.chapterId == "chapter-b") error("stopped")
                    calls++
                    return real.inspect(chapter)
                }
            }
        assertThrows<IllegalStateException> { reconciliation(failing).run() }
        assertTrue(calls > 0)
        assertEquals(listOf("a-new"), store.all().map { it.id })
        assertTrue(candidates.hasCandidates())
        assertEquals(1, reconciliation().run())
        assertEquals(setOf("a-new", "b-new"), store.all().mapTo(mutableSetOf()) { it.id })
        assertEquals(0, reconciliation().run())
    }

    @Test
    fun `the copies left as candidates are settled into downloaded chapters`() {
        val migrated =
            PersistenceFixture(
                directory.resolve("older.sqlite"),
                listOf(BusinessPersistence.MIGRATIONS, "classpath:db/downloaded-chapters"),
            )
        val older = DownloadedOutputs(directory.resolve("older-downloads"))
        older.write("dup-old", relative = "library/manga-Manga-1a2b3c4d/chapter-Repost-dup-old")
        older.write("dup-new", cbz = true, relative = "library/manga-Manga-1a2b3c4d/chapter-Repost-dup-new.cbz", broken = true)
        DownloadCandidateReconciliationService(migrated.bean(), LocalChapterOutputReader(older.root)).run()
        val registered = migrated.bean<DownloadedChapterStore>().all().associateBy { it.id }
        // The newest copy of the repost is broken: the older one stays, with its id and date.
        assertEquals(setOf("dup-old", "admitted", "late", "imported", "restored", "outside"), registered.keys)
        assertEquals(30L, registered.getValue("dup-old").createdAt)
        assertEquals("22222222-2222-4222-8222-222222222222", registered.getValue("dup-old").chapterKey)
        assertEquals("library/manga-Manga-1a2b3c4d/chapter-Listed-admitted", registered.getValue("admitted").relativePath)
        assertEquals(listOf("dup-new"), migrated.bean<OutputRemovalStore>().removals().map { it.downloadId })
    }
}
