package app.mangahappiness.domain

import app.mangahappiness.domain.models.catalog.Chapter
import app.mangahappiness.domain.models.library.ChapterKeys
import app.mangahappiness.domain.models.library.LibraryChapter
import app.mangahappiness.domain.models.progress.ChapterIdentity
import app.mangahappiness.domain.models.source.SourceReference
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ChapterKeyResolutionTest {
    private fun chapter(id: String) = Chapter(SourceReference("toon", id, """{"id":"$id"}"""), "work", "Capítulo 225", "225")

    private fun identity(id: String) = ChapterIdentity("toon", "work", id)

    /** The source changed `obra/cap-225` into `cap-225`; `cap-1` is another chapter. */
    private val list =
        listOf(
            LibraryChapter(chapter("cap-225"), 1, 2, key = "key-225"),
            LibraryChapter(chapter("obra/cap-225"), 1, 1, false, "cap-225", "key-225"),
            LibraryChapter(chapter("cap-1"), 1, 2, key = "key-1"),
        )

    @Test
    fun `the current version and each previous one resolve to the same key`() {
        val keys = ChapterKeys(list)
        assertEquals("key-225", keys.keyOf(identity("obra/cap-225")))
        assertEquals("cap-225", keys.current("key-225")?.id)
        assertTrue(keys.isCurrent(identity("cap-225")))
        assertFalse(keys.isCurrent(identity("obra/cap-225")))
        assertNull(keys.keyOf(identity("never-listed")))
    }
}
