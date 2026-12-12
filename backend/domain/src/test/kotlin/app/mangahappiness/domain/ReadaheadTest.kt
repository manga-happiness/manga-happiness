package app.mangahappiness.domain

import app.mangahappiness.domain.models.catalog.Chapter
import app.mangahappiness.domain.models.library.LibraryRuleViolation
import app.mangahappiness.domain.models.library.ReadaheadSettings
import app.mangahappiness.domain.models.source.SourceReference
import app.mangahappiness.domain.services.ChapterVariantBusinessService
import app.mangahappiness.domain.services.ReadaheadBusinessService
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

class ReadaheadTest {
    @Test
    fun `settings have fixed choices and default to the next two downloaded chapter neighbours`() {
        assertEquals(ReadaheadSettings(2, false, true), ReadaheadSettings())
        listOf(0, 1, 2, 5, 10).forEach { ReadaheadSettings(it) }
        assertThrows<LibraryRuleViolation> { ReadaheadSettings(3) }
    }

    @Test
    fun `the window begins after the current chapter and ends with the list`() {
        assertEquals(listOf("51", "52"), candidates("50"))
        assertEquals(listOf("53"), candidates("52", count = 5))
        assertEquals(emptyList<String>(), candidates("49"))
    }

    @Test
    fun `read and unavailable chapters count in the window`() {
        assertEquals(listOf("52"), candidates("50", read = setOf("51")))
        assertEquals(listOf("51", "52"), candidates("50", read = emptySet()))
        assertEquals(listOf("51"), candidates("50", unavailable = setOf("52")))
    }

    @Test
    fun `only the displayed variant of a following chapter is a candidate`() {
        val groups = ChapterVariantBusinessService.groups(listed + chapter("51v2", "51"))
        val collapsed = ChapterVariantBusinessService.collapsed(groups, "50")
        assertEquals(
            listOf("51v2", "52"),
            ReadaheadBusinessService.candidates(collapsed, "50", 2, emptySet(), emptySet()).map { it.reference.id },
        )
    }

    private fun candidates(
        current: String,
        count: Int = 2,
        read: Set<String> = emptySet(),
        unavailable: Set<String> = emptySet(),
    ): List<String> = ReadaheadBusinessService.candidates(listed, current, count, read, unavailable).map { it.reference.id }

    private val listed = (53 downTo 50).map { chapter(it.toString()) }

    private fun chapter(
        id: String,
        number: String = id,
    ) = Chapter(SourceReference("toon", id, """{"id":"$id"}"""), "work", "Chapter $id", number)
}
