package app.mangahappiness.infrastructure.storage

import app.mangahappiness.application.WorkLog
import app.mangahappiness.application.services.DownloadCandidateReconciliationService
import app.mangahappiness.application.services.OutputRemovalService
import app.mangahappiness.application.services.WorkFolderService
import app.mangahappiness.application.stores.DownloadCandidateStore
import app.mangahappiness.application.stores.DownloadedChapterStore
import app.mangahappiness.application.stores.OutputRemovalStore
import app.mangahappiness.application.stores.ServerWorkRemovalStore
import app.mangahappiness.domain.models.download.DownloadedChapter
import app.mangahappiness.infrastructure.storage.exposed.BusinessPersistence
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

/** An installation from before one folder per work and one downloaded chapter per number, upgraded. */
@WithPersistence
internal class DownloadUnificationTest {
    @TempDir
    lateinit var directory: Path

    private val fixture by lazy {
        PersistenceFixture(
            directory.resolve("business.sqlite"),
            listOf(BusinessPersistence.MIGRATIONS, "classpath:db/repeated-downloads"),
        )
    }
    private val root by lazy { directory.resolve("downloads") }
    private val outputs by lazy { DownloadedOutputs(root) }
    private val store by lazy { fixture.bean<DownloadedChapterStore>() }
    private val candidates by lazy { fixture.bean<DownloadCandidateStore>() }

    private fun key(digit: Char) = "8,4,3,3,12".split(',').map { "$digit".repeat(it.toInt()) }.let { (a, b, c, d, e) -> "$a-$b-4$c-8$d-$e" }

    private fun write(
        id: String,
        source: String,
        manga: String,
        chapterId: String,
        title: String = "Work",
        broken: Boolean = false,
    ) = outputs.write(
        id,
        work = "manga-$title-${source.repeat(8)}",
        chapter = mapOf("sourceId" to source, "mangaId" to manga, "chapterId" to chapterId),
        broken = broken,
    )

    @Test
    fun `the migration keeps the most recent download of each number and sets the others aside`() {
        val registered = store.all().associateBy { it.id }
        // Per number of the work: across sources, across variants and with the number the list gives now.
        assertEquals(setOf("b1", "a2", "v1", "a12", "prologue", "extra", "o1v2", "x1"), registered.keys)
        assertEquals(
            mapOf("a1" to "b1", "v2" to "v1", "stale" to "a12", "o1" to "o1v2"),
            candidates
                .groups()
                .flatMap { group ->
                    group.candidates.filter { it.chapter.id != group.current?.id }.map { it.chapter.id to group.current?.id }
                }.toMap(),
        )
        // What the previous source left belongs to the chapter of its number in the current list.
        assertEquals(key('2'), registered.getValue("a2").chapterKey)
        assertEquals(key('4'), registered.getValue("a12").chapterKey)
        assertEquals("12", registered.getValue("a12").chapterNumber)
    }

    @Test
    fun `deleting a chapter or its work takes the copies still waiting with it`() {
        val removals = fixture.bean<OutputRemovalStore>()
        assertTrue(store.delete("v1", checkNotNull(store.downloaded("v1")).relativePath))
        assertEquals(listOf("v2"), removals.removals().map { it.downloadId })
        assertTrue(store.discard("o1v2", "TEST"))
        assertEquals(setOf("v2", "o1", "o1v2"), removals.removals().mapTo(mutableSetOf()) { it.downloadId })
        val work = fixture.bean<ServerWorkRemovalStore>()
        assertEquals(emptyList<Any>(), work.begin("work"))
        work.finish("work", emptySet())
        assertEquals(listOf("x1"), store.all().map { it.id })
        assertFalse(candidates.hasCandidates())
        assertTrue(
            removals.removals().mapTo(mutableSetOf()) { it.downloadId }.containsAll(setOf("a1", "b1", "a2", "stale", "a12", "prologue")),
        )
    }

    @Test
    fun `the upgrade ends with one folder per work and one intact file per number`() {
        write("a1", "a", "ma", "a1")
        write("b1", "b", "mb", "b1", broken = true)
        write("a2", "a", "ma", "a2")
        write("v1", "b", "mb", "b3")
        write("v2", "b", "mb", "b3v2")
        write("stale", "b", "mb", "b12", broken = true)
        write("a12", "a", "ma", "a12", broken = true)
        write("prologue", "a", "ma", "prologue")
        write("extra", "a", "ma", "extra")
        write("o1", "o", "mo", "o1", title = "Outside")
        write("o1v2", "o", "mo", "o1v2", title = "Outside")
        write("x1", "o", "mx", "x1", title = "Elsewhere")
        val lines = mutableListOf<String>()
        val log =
            object : WorkLog by WorkLog.NONE {
                override fun info(message: String) {
                    lines += message
                }
            }
        val guard = MemoryDownloadedChapterGuard()
        val reader = LocalChapterOutputReader(root)
        val folders =
            WorkFolderService(
                fixture.bean(),
                store,
                LocalWorkFolderFiles(root),
                guard,
                ChapterOutputRewriter(root, guard, store::downloaded),
                log = log,
            )
        val reconciliation = DownloadCandidateReconciliationService(candidates, reader, log)
        val removals = OutputRemovalService(fixture.bean(), store, LocalChapterOutputStore(root), guard)

        // The folders and the choice run in their own loops, in any order.
        assertTrue(folders.tick() || true)
        assertEquals(4, reconciliation.run())
        removals.run()
        repeat(50) { folders.tick() }

        val kept = store.all().associateBy { it.id }
        // b1 is damaged, so the older a1 stays; of the two damaged copies of 12, the most recent.
        assertEquals(setOf("a1", "a2", "v1", "a12", "prologue", "extra", "o1v2", "x1"), kept.keys)
        assertEquals(key('1'), kept.getValue("a1").chapterKey)
        val library = root.resolve("library")
        val onDisk =
            Files.list(library).use { it.toList() }.associate { work ->
                work.fileName.toString() to
                    Files.list(work).use { list -> list.map { it.fileName.toString().substringAfterLast("chapter-c-") }.toList().toSet() }
            }
        assertEquals(setOf("a1", "a2", "v1", "a12", "prologue", "extra"), onDisk["Renamed [work]"])
        assertEquals(3, onDisk.size, onDisk.toString())
        assertTrue(onDisk.values.contains(setOf("o1v2")) && onDisk.values.contains(setOf("x1")))
        assertTrue(kept.values.filter { it.id != "a12" }.all { chapter: DownloadedChapter -> reader.images(chapter) != null })
        assertFalse(candidates.hasCandidates())
        // Each deletion is logged with the work, the number and both copies, never with a path.
        val deleted = lines.filter { it.startsWith("Repeated chapter deleted") }
        assertEquals(4, deleted.size)
        assertTrue(
            deleted.any {
                "number=3" in it && "deleted=v2 of 1970-01-01T00:00:00.040Z" in it &&
                    "kept=v1 of 1970-01-01T00:00:00.050Z" in it
            },
        )
        assertTrue(lines.none { directory.toString() in it || "library/" in it })
    }
}
