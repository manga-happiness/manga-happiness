package app.mangahappiness.domain

import app.mangahappiness.domain.models.catalog.ChapterNumber
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ChapterNumberTest {
    private fun source(raw: String?) = ChapterNumber.ofSource(raw)?.text

    private fun named(
        name: String,
        title: String? = null,
    ) = ChapterNumber.recognize(null, name, title)?.text

    @Test
    fun `equivalent spellings share one canonical number`() {
        assertEquals("10.5", source("10,50"))
        assertEquals("10.5", source("010.5"))
        assertEquals("10.5", source("10.5"))
        assertEquals("12", source(" 12 "))
        assertEquals("100", source("100"))
        assertEquals("0", source("0.0"))
        assertEquals(ChapterNumber.ofSource("10,50"), ChapterNumber.ofSource("10.5"))
        assertEquals(ChapterNumber.ofSource("10,50").hashCode(), ChapterNumber.ofSource("10.5").hashCode())
    }

    @Test
    fun `negative, sentinel, blank and malformed numbers are absent`() {
        assertNull(source("-1"))
        assertNull(source("-2"))
        assertNull(source(""))
        assertNull(source(null))
        assertNull(source("10.5a"))
        assertNull(source("10-11"))
        assertNull(source("1.2.3"))
    }

    @Test
    fun `digit limits are enforced`() {
        assertEquals("999999999.999999999", source("999999999.999999999"))
        assertNull(source("1234567890"))
        assertNull(source("1.1234567890"))
    }

    @Test
    fun `decimal numbers compare by value`() {
        val numbers = listOf("11", "10.5", "2", "10").map { checkNotNull(ChapterNumber.ofSource(it)) }
        assertEquals(listOf("2", "10", "10.5", "11"), numbers.sorted().map { it.text })
        assertEquals(10L, checkNotNull(ChapterNumber.ofSource("10.5")).whole)
        assertFalse(checkNotNull(ChapterNumber.ofSource("10.5")).isWhole)
        assertTrue(checkNotNull(ChapterNumber.ofSource("10.0")).isWhole)
    }

    @Test
    fun `the source number wins over the name`() {
        assertEquals("7", ChapterNumber.recognize("7", "Capítulo 99")?.text)
        assertEquals("99", ChapterNumber.recognize("-1", "Capítulo 99")?.text)
    }

    @Test
    fun `names supply a missing number`() {
        assertEquals("10.5", named("Capítulo 10.5 - Especial"))
        assertEquals("10.5", named("Cap. 10,5"))
        assertEquals("21", named("Vol. 3 Cap. 21"))
        assertEquals("21", named("Volume 3 Capítulo 21"))
        assertEquals("4", named("Mokushiroku Alice Vol.1 Ch. 4: Misrepresentation"))
        assertEquals("567", named("Bleach 567: Down With Snowwhite"))
        assertEquals("12", named("Tomo 2 - 12"))
    }

    @Test
    fun `the work title is ignored in the name`() {
        assertEquals("5", named("20th Century Boys 5", "20th Century Boys"))
        assertEquals("3", named("Solo Leveling 2 - Capítulo 3", "Solo Leveling 2"))
    }

    @Test
    fun `suffixes follow Komikku's recognition`() {
        assertEquals("10.99", named("Capítulo 10 extra"))
        assertEquals("10.97", named("Capítulo 10 especial"))
        assertEquals("10.1", named("Capítulo 10a"))
    }

    @Test
    fun `names without numbers have none`() {
        assertNull(named("Prólogo"))
        assertNull(named("Extra"))
        assertNull(named(""))
    }
}
