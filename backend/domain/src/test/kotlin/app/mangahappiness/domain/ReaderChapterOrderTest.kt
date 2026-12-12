package app.mangahappiness.domain

import app.mangahappiness.domain.models.catalog.Chapter
import app.mangahappiness.domain.models.source.SourceReference
import app.mangahappiness.domain.services.ReaderChapterOrderBusinessService
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class ReaderChapterOrderTest {
    private fun chapter(
        id: String,
        number: String? = id,
    ) = Chapter(SourceReference("toon", id, """{"id":"$id"}"""), "work", "Chapter $id", number)

    @Test
    fun `numbered chapters follow their numbers`() {
        val listed = listOf(chapter("11"), chapter("10.5"), chapter("2"), chapter("10"))
        assertEquals(listOf("2", "10", "10.5", "11"), ReaderChapterOrderBusinessService.ordered(listed).map { it.reference.id })
        val (previous, next) = ReaderChapterOrderBusinessService.neighbours(listed, "10")
        assertEquals("2", previous?.reference?.id)
        assertEquals("10.5", next?.reference?.id)
    }

    @Test
    fun `chapters without a parseable number follow the reversed source order`() {
        val listed = listOf(chapter("c", "Extra"), chapter("b", "2"), chapter("a", null))
        assertEquals(listOf("a", "b", "c"), ReaderChapterOrderBusinessService.ordered(listed).map { it.reference.id })
        val (previous, next) = ReaderChapterOrderBusinessService.neighbours(listed, "c")
        assertEquals("b", previous?.reference?.id)
        assertNull(next)
    }

    @Test
    fun `equal numbers keep the reading order and unknown chapters have no neighbours`() {
        val listed = listOf(chapter("y", "3"), chapter("x", "3"), chapter("w", "1"))
        assertEquals(listOf("w", "x", "y"), ReaderChapterOrderBusinessService.ordered(listed).map { it.reference.id })
        assertEquals(null to null, ReaderChapterOrderBusinessService.neighbours(listed, "missing"))
        val (first, _) = ReaderChapterOrderBusinessService.neighbours(listed, "w")
        assertNull(first)
    }

    @Test
    fun `a chapter without a number keeps its position among numbered ones`() {
        // Reversed source order: 2, 1, Extra, 3.
        val listed = listOf(chapter("3"), chapter("x", "Extra"), chapter("1"), chapter("2"))
        assertEquals(listOf("1", "2", "x", "3"), ReaderChapterOrderBusinessService.ordered(listed).map { it.reference.id })
    }

    @Test
    fun `comma decimals and padded numbers are ordered by value`() {
        val listed = listOf(chapter("c", "11"), chapter("b", "10,5"), chapter("a", "010"))
        assertEquals(listOf("a", "b", "c"), ReaderChapterOrderBusinessService.ordered(listed).map { it.reference.id })
    }

    @Test
    fun `a number recognized from the name places the chapter`() {
        val named = Chapter(SourceReference("toon", "n", """{"id":"n"}"""), "work", "Capítulo 1.5", null)
        val listed = listOf(chapter("2"), named, chapter("1"))
        assertEquals(listOf("1", "n", "2"), ReaderChapterOrderBusinessService.ordered(listed).map { it.reference.id })
    }
}
