package app.mangahappiness.domain

import app.mangahappiness.domain.models.catalog.MangaIdentity
import app.mangahappiness.domain.models.download.OutputPlace
import app.mangahappiness.domain.models.download.WorkFolderOwner
import app.mangahappiness.domain.services.OutputLayoutBusinessService
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class OutputLayoutTest {
    private val library = WorkFolderOwner.Library("mh-01JFABC")

    private fun folder(title: String) = OutputLayoutBusinessService.folder(title, library).name

    @Test
    fun `a library work's folder is its name and its id`() {
        assertEquals("Solo Leveling [mh-01JFABC]", folder("Solo Leveling"))
        assertEquals("Solo Leveling", OutputLayoutBusinessService.folder("Solo Leveling", library).series)
        assertEquals(" [mh-01JFABC]", OutputLayoutBusinessService.suffix(library))
    }

    @Test
    fun `characters a file name cannot have leave the folder name`() {
        assertEquals("ReZero  Parte 2 [mh-01JFABC]", folder("Re:Zero / Parte 2?"))
        assertEquals("untitled [mh-01JFABC]", folder("???"))
        assertEquals("untitled [mh-01JFABC]", folder("../.."))
        assertEquals("俺だけレベルアップな件 [mh-01JFABC]", folder("俺だけレベルアップな件"))
    }

    @Test
    fun `a long name is cut without a space before the id`() {
        val name = folder("a".repeat(59) + " " + "b".repeat(80))
        assertEquals("a".repeat(59) + " [mh-01JFABC]", name)
        assertTrue(OutputLayoutBusinessService.isFolder(name))
    }

    @Test
    fun `works outside the library are told apart by source and work`() {
        val a = OutputLayoutBusinessService.folder("Same", WorkFolderOwner.Source(MangaIdentity("one", "1"))).name
        val b = OutputLayoutBusinessService.folder("Same", WorkFolderOwner.Source(MangaIdentity("one", "2"))).name
        val c = OutputLayoutBusinessService.folder("Same", WorkFolderOwner.Source(MangaIdentity("two", "1"))).name
        assertEquals(3, setOf(a, b, c).size)
        assertTrue(
            listOf(a, b, c).all {
                it.matches(Regex("""Same \[[0-9a-f]{8}-[0-9a-f]{8}]""")) &&
                    OutputLayoutBusinessService.isFolder(it)
            },
        )
        assertNotEquals(a, folder("Same"))
    }

    @Test
    fun `places of both layouts are read back`() {
        for (work in listOf("Solo Leveling [mh-01JFABC]", "manga-Solo Leveling-1a2b3c4d")) {
            val path = OutputPlace(work, OutputLayoutBusinessService.output("Cap. 1", "job-1", cbz = true)).relativePath
            assertEquals("library/$work/chapter-Cap 1-job-1.cbz", path)
            assertEquals(OutputPlace(work, "chapter-Cap 1-job-1.cbz"), OutputLayoutBusinessService.place(path, "job-1", cbz = true))
            assertNull(OutputLayoutBusinessService.place(path, "job-1", cbz = false))
            assertNull(OutputLayoutBusinessService.place(path, "job-2", cbz = true))
        }
        assertEquals("manga-Solo Leveling-", OutputLayoutBusinessService.legacyFolder("Solo Leveling", "source").dropLast(8))
    }

    @Test
    fun `anything outside the layout is refused`() {
        for (path in listOf(
            "library/Solo Leveling/chapter-1-job-1",
            "library/manga-/chapter-1-job-1",
            "library/../chapter-1-job-1",
            "library/Work [id]/../chapter-1-job-1",
            "library/Work [id]\\x/chapter-1-job-1",
            "library/Work [id]/page-job-1",
            "library/Work [id]/chapter-",
            "other/Work [id]/chapter-1-job-1",
            "/library/Work [id]/chapter-1-job-1",
            "library/Work [i/d]/chapter-1-job-1",
        )) {
            assertNull(OutputLayoutBusinessService.place(path), path)
        }
        assertFalse(OutputLayoutBusinessService.isFolder("[id]"))
        assertFalse(OutputLayoutBusinessService.isFolder(".."))
    }
}
