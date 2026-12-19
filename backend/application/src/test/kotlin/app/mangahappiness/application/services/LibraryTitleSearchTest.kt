package app.mangahappiness.application.services

import app.mangahappiness.application.models.LibraryCandidate
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class LibraryTitleSearchTest {
    private val typographic = LibraryCandidate("1", "source", "Academy\u2019s Genius Swordmaster", hasSourceCover = false)
    private val ascii = LibraryCandidate("2", "source", "The Knight's \"Return\" - Part One", hasSourceCover = false)

    private fun titles(query: String): List<String> =
        selectLibraryPage(listOf(typographic, ascii), query, 1, 10) { true }.items.map { it.title }

    @Test
    fun `typographic and ASCII apostrophes match each other`() {
        assertEquals(listOf(typographic.title), titles("Academy's Genius Swordmaster"))
        assertEquals(listOf(typographic.title), titles("academy\u2019s genius"))
        assertEquals(listOf(ascii.title), titles("Knight\u2019s"))
    }

    @Test
    fun `typographic quotes and dashes match their ASCII forms`() {
        assertEquals(listOf(ascii.title), titles("\u201CReturn\u201D \u2013 Part"))
    }

    @Test
    fun `accents and case still fold`() {
        assertEquals("academy's genius swordmaster", foldedLibraryTitle("ACADÉMY\u2019S Genius Swordmaster"))
    }
}
