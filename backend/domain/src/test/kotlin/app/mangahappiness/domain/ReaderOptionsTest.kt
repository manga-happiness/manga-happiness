package app.mangahappiness.domain

import app.mangahappiness.domain.models.reader.ReaderDirection
import app.mangahappiness.domain.models.reader.ReaderFit
import app.mangahappiness.domain.models.reader.ReaderMode
import app.mangahappiness.domain.models.reader.ReaderOptions
import app.mangahappiness.domain.models.reader.ReaderRuleViolation
import app.mangahappiness.domain.models.reader.ReaderWorkKey
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

class ReaderOptionsTest {
    @Test
    fun `built-in default is paged, Japanese, single page from image 1 and fit to screen`() {
        val default = ReaderOptions.DEFAULT
        assertEquals(ReaderMode.AUTOMATIC, default.mode)
        assertEquals(ReaderDirection.RTL, default.direction)
        assertEquals(false, default.doublePage)
        assertEquals(1, default.doublePageStart)
        assertEquals(ReaderFit.SCREEN, default.fit)
    }

    @Test
    fun `double page start must be a positive image position`() {
        listOf(0, -1, ReaderOptions.MAX_DOUBLE_PAGE_START + 1).forEach { start ->
            val failure = assertThrows<ReaderRuleViolation> { ReaderOptions(doublePageStart = start) }
            assertEquals(ReaderRuleViolation.INVALID_DOUBLE_PAGE_START, failure.code)
        }
        assertEquals(2, ReaderOptions(doublePage = true, doublePageStart = 2).doublePageStart)
    }

    @Test
    fun `wire values are parsed strictly`() {
        assertEquals(ReaderMode.VERTICAL, ReaderMode.fromWire("vertical"))
        assertEquals(ReaderDirection.LTR, ReaderDirection.fromWire("ltr"))
        assertEquals(ReaderFit.WIDTH, ReaderFit.fromWire("width"))
        assertEquals(ReaderRuleViolation.INVALID_MODE, assertThrows<ReaderRuleViolation> { ReaderMode.fromWire("VERTICAL") }.code)
        assertEquals(ReaderRuleViolation.INVALID_DIRECTION, assertThrows<ReaderRuleViolation> { ReaderDirection.fromWire("up") }.code)
        assertEquals(ReaderRuleViolation.INVALID_FIT, assertThrows<ReaderRuleViolation> { ReaderFit.fromWire("") }.code)
    }

    @Test
    fun `work keys compare by their form and values`() {
        assertEquals(ReaderWorkKey.Library("lib-1"), ReaderWorkKey.Library("lib-1"))
        assertEquals(ReaderWorkKey.Source("toon", "42"), ReaderWorkKey.Source("toon", "42"))
        assertNotEquals(ReaderWorkKey.Source("toon", "42"), ReaderWorkKey.Source("toon", "43"))
        assertNotEquals(ReaderWorkKey.Library("42"), ReaderWorkKey.Source("toon", "42"))
        assertEquals(ReaderRuleViolation.INVALID_WORK, assertThrows<ReaderRuleViolation> { ReaderWorkKey.Library(" ") }.code)
        assertEquals(ReaderRuleViolation.INVALID_WORK, assertThrows<ReaderRuleViolation> { ReaderWorkKey.Source("toon", "") }.code)
    }
}
