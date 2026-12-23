package app.mangahappiness.domain

import app.mangahappiness.domain.models.catalog.Chapter
import app.mangahappiness.domain.models.download.ChapterGroup
import app.mangahappiness.domain.models.download.DownloadCandidate
import app.mangahappiness.domain.models.download.DownloadOrigin
import app.mangahappiness.domain.models.download.DownloadedChapter
import app.mangahappiness.domain.models.download.OutputFormat
import app.mangahappiness.domain.models.library.ChapterKeys
import app.mangahappiness.domain.models.library.LibraryChapter
import app.mangahappiness.domain.models.progress.ChapterIdentity
import app.mangahappiness.domain.models.source.SourceReference
import app.mangahappiness.domain.services.ChapterKeyBusinessService
import app.mangahappiness.domain.services.ChapterVariantBusinessService
import app.mangahappiness.domain.services.DownloadedChapterBusinessService
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

class DownloadedChapterRulesTest {
    private fun chapter(
        id: String,
        number: String = "225",
        name: String = "Capítulo $number",
    ) = Chapter(SourceReference("toon", id, """{"id":"$id"}"""), "work", name, number)

    private fun identity(id: String) = ChapterIdentity("toon", "work", id)

    /** The source changed `obra/cap-225` into `cap-225`; `cap-1` is another chapter. */
    private val list =
        listOf(
            LibraryChapter(chapter("cap-225"), 1, 2, key = "key-225"),
            LibraryChapter(chapter("obra/cap-225"), 1, 1, false, "cap-225", "key-225"),
            LibraryChapter(chapter("cap-1", "1"), 1, 2, key = "key-1"),
        )

    private fun downloaded(
        id: String,
        chapterId: String,
        key: String? = null,
        libraryId: String? = if (key != null) "work-1" else null,
        createdAt: Long = 10,
        format: OutputFormat = OutputFormat.CBZ,
    ) = DownloadedChapter(
        id,
        libraryId,
        key,
        "toon",
        "work",
        chapterId,
        "225",
        "Obra",
        "Capítulo",
        "library/manga-obra/chapter-x-$id${if (format == OutputFormat.CBZ) ".cbz" else ""}",
        format,
        3,
        100,
        DownloadOrigin.DOWNLOADED,
        createdAt,
    )

    @Test
    fun `a library chapter reads the downloaded chapter of its key, a previous version included`() {
        val keys = ChapterKeyBusinessService.keys(list)
        val downloads = listOf(downloaded("old", "obra/cap-225", "key-225"), downloaded("other", "cap-1", "key-1"))
        val read = DownloadedChapterBusinessService.of(downloads, keys, identity("cap-225"), "work-1")
        assertEquals("old", read?.id)
        assertTrue(DownloadedChapterBusinessService.previousVersion(read!!, identity("cap-225")))
        assertEquals("old", DownloadedChapterBusinessService.of(downloads, keys, identity("obra/cap-225"))?.id)
        assertFalse(DownloadedChapterBusinessService.previousVersion(read, identity("obra/cap-225")))
        assertEquals("other", DownloadedChapterBusinessService.of(downloads, keys, identity("cap-1"))?.id)
        // Another work's downloaded chapter of the same key is not this work's.
        assertNull(DownloadedChapterBusinessService.of(downloads, keys, identity("cap-225"), "work-2"))
    }

    @Test
    fun `outside the library a chapter reads the downloaded chapter of its source identity`() {
        val downloads = listOf(downloaded("a", "cap-225"), downloaded("b", "obra/cap-225"))
        assertEquals("a", DownloadedChapterBusinessService.of(downloads, ChapterKeys.NONE, identity("cap-225"))?.id)
        assertEquals("b", DownloadedChapterBusinessService.of(downloads, ChapterKeys.NONE, identity("obra/cap-225"))?.id)
        assertNull(DownloadedChapterBusinessService.of(downloads, ChapterKeys.NONE, identity("cap-1")))
        assertEquals(ChapterGroup.Unkeyed(identity("cap-225")), downloads.first().group)
    }

    @Test
    fun `a downloaded chapter linked to its work without a key is found by identity, and a stale key counts as none`() {
        val keys = ChapterKeyBusinessService.keys(list)
        val linked = downloaded("linked", "never-listed", key = null, libraryId = "work-1")
        assertEquals("linked", DownloadedChapterBusinessService.of(listOf(linked), keys, identity("never-listed"), "work-1")?.id)
        // The work moved to another source: its old keys are no longer listed.
        val stale = downloaded("stale", "gone", "key-of-an-earlier-list")
        assertEquals("stale", DownloadedChapterBusinessService.of(listOf(stale), keys, identity("gone"), "work-1")?.id)
        assertThrows<IllegalArgumentException> { downloaded("bad", "cap-1", "key-1", libraryId = null) }
    }

    @Test
    fun `a new download replaces the downloaded chapter in its place and only that one`() {
        val existing = listOf(downloaded("old", "obra/cap-225", "key-225"), downloaded("free", "cap-1"))
        assertEquals("old", DownloadedChapterBusinessService.replaced(existing, downloaded("new", "cap-225", "key-225"))?.id)
        assertNull(DownloadedChapterBusinessService.replaced(existing, downloaded("old", "obra/cap-225", "key-225")))
        assertEquals("free", DownloadedChapterBusinessService.replaced(existing, downloaded("again", "cap-1"))?.id)
        // Another variant of the number takes its place too; another number, or another work, does not.
        assertEquals("old", DownloadedChapterBusinessService.replaced(existing, downloaded("variant", "cap-225v2", "key-225v2"))?.id)
        assertNull(
            DownloadedChapterBusinessService.replaced(existing, downloaded("next", "cap-226", "key-226").copy(chapterNumber = "226")),
        )
        assertNull(DownloadedChapterBusinessService.replaced(existing, downloaded("elsewhere", "cap-225", "key-225", libraryId = "work-2")))
    }

    @Test
    fun `variants keep their own downloaded chapters and the most recent one is shown`() {
        val chapters = listOf(chapter("a", "224"), chapter("b", "224", "Capítulo 224v2"), chapter("c", "225"))
        val variantList = chapters.mapIndexed { index, it -> LibraryChapter(it, 1, 2, key = "key-$index") }
        val keys = ChapterKeyBusinessService.keys(variantList)
        val downloads = listOf(downloaded("first", "a", "key-0", createdAt = 30), downloaded("second", "b", "key-1", createdAt = 20))
        val groups =
            ChapterVariantBusinessService.groups(
                chapters,
                downloadedAt = { DownloadedChapterBusinessService.of(downloads, keys, ReadingIdentity.of(it))?.createdAt },
            )
        assertEquals(listOf("a", "c"), groups.map { it.shown.reference.id })
        assertEquals("first", DownloadedChapterBusinessService.of(downloads, keys, identity("a"))?.id)
        assertEquals("second", DownloadedChapterBusinessService.of(downloads, keys, identity("b"))?.id)
    }

    @Test
    fun `the relative path comes from the last components of the recorded path`() {
        fun candidate(
            path: String,
            format: OutputFormat = OutputFormat.FOLDER,
            id: String = "job-1",
        ) = DownloadCandidate(downloaded(id, "cap-1", format = format).copy(relativePath = ""), path, 1, 1)

        assertEquals(
            "library/manga-Obra-1a2b3c4d/chapter-Cap 1-job-1",
            DownloadedChapterBusinessService.relativePath(candidate("/srv/downloads/library/manga-Obra-1a2b3c4d/chapter-Cap 1-job-1")),
        )
        // A download folder whose own path contains the layout keeps only its last components.
        assertEquals(
            "library/manga-x-1a2b3c4d/chapter-c-job-1",
            DownloadedChapterBusinessService.relativePath(
                candidate("/srv/library/manga-archive/downloads/library/manga-x-1a2b3c4d/chapter-c-job-1"),
            ),
        )
        assertEquals(
            "library/manga-x/chapter-c-job-1.cbz",
            DownloadedChapterBusinessService.relativePath(
                candidate("""C:\dados\library\manga-x\downloads\library\manga-x\chapter-c-job-1.cbz""", OutputFormat.CBZ),
            ),
        )
        assertEquals(
            "library/manga-x/chapter-c-job-1",
            DownloadedChapterBusinessService.relativePath(candidate("library/manga-x/chapter-c-job-1")),
        )
        // Outside the layout: another id, the wrong format, a missing level.
        assertNull(DownloadedChapterBusinessService.relativePath(candidate("/d/library/manga-x/chapter-c-job-2")))
        assertNull(DownloadedChapterBusinessService.relativePath(candidate("/d/library/manga-x/chapter-c-job-1.cbz")))
        assertNull(DownloadedChapterBusinessService.relativePath(candidate("/d/library/manga-x/chapter-c-job-1", OutputFormat.CBZ)))
        assertNull(DownloadedChapterBusinessService.relativePath(candidate("/d/other/manga-x/chapter-c-job-1")))
        assertNull(DownloadedChapterBusinessService.relativePath(candidate("/d/library/work/chapter-c-job-1")))
        assertNull(DownloadedChapterBusinessService.relativePath(candidate("manga-x/chapter-c-job-1")))
    }

    @Test
    fun `copies of a chapter are grouped by key or identity, newest first`() {
        fun candidate(
            id: String,
            chapterId: String,
            key: String?,
            createdAt: Long,
            admittedAt: Long = createdAt,
            sequence: Long = 0,
        ) = DownloadCandidate(downloaded(id, chapterId, key, createdAt = createdAt), "p", admittedAt, sequence)

        val groups =
            DownloadedChapterBusinessService.groups(
                listOf(
                    candidate("older", "obra/cap-225", "key-225", 10),
                    candidate("newer", "cap-225", "key-225", 30),
                    candidate("tie-low", "cap-1", null, 20, 5, 1),
                    candidate("tie-high", "cap-1", null, 20, 5, 2),
                ),
            )
        assertEquals(listOf(listOf("newer", "older"), listOf("tie-high", "tie-low")), groups.map { group -> group.map { it.chapter.id } })
    }
}

private object ReadingIdentity {
    fun of(chapter: Chapter) = ChapterIdentity(chapter.reference.sourceId, chapter.mangaId, chapter.reference.id)
}
