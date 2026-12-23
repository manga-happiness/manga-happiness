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
    fun `an alternative name finds the work once in its own place`() {
        val solo = LibraryCandidate("3", "source", "Solo Leveling", false, alternativeTitles = listOf("na honjaman", "ore dake level up"))
        val level = LibraryCandidate("4", "source", "A Level", true, alternativeTitles = emptyList())

        fun page(
            query: String,
            number: Int = 1,
            size: Int = 10,
            matches: (LibraryCandidate) -> Boolean = { true },
        ) = selectLibraryPage(listOf(solo, level), query, number, size, hideNsfw = false, matchesCategories = matches)
        assertEquals(listOf("Solo Leveling"), page("HONJAMAN").items.map { it.title })
        // Ordered and paged by the shown name, once even when several names match.
        assertEquals(listOf("A Level", "Solo Leveling"), page("level").items.map { it.title })
        assertEquals(listOf("Solo Leveling"), page("level", number = 2, size = 1).items.map { it.title })
        assertEquals(emptyList<LibraryCandidate>(), page("honjaman") { it.libraryId != "3" }.items)
        assertEquals(emptyList<LibraryCandidate>(), page("honjamen").items)
    }

    @Test
    fun `accents and case still fold`() {
        assertEquals("academy's genius swordmaster", foldedLibraryTitle("ACADÉMY\u2019S Genius Swordmaster"))
    }
}
