package app.mangahappiness.domain

import app.mangahappiness.domain.models.library.Category
import app.mangahappiness.domain.models.library.CategoryRule
import app.mangahappiness.domain.models.library.LibraryRuleViolation
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

class CategoryRuleTest {
    @Test
    fun `an empty rule admits every work`() {
        assertTrue(CategoryRule().admits(emptySet()))
        assertTrue(CategoryRule().admits(setOf("weekly")))
    }

    @Test
    fun `exclusion wins over inclusion`() {
        val rule = CategoryRule(include = setOf("weekly"), exclude = setOf("paused"))
        assertFalse(rule.admits(setOf("weekly", "paused")))
        assertTrue(rule.admits(setOf("weekly")))
        assertFalse(rule.admits(setOf("other")))
        assertFalse(rule.admits(emptySet()))
    }

    @Test
    fun `uncategorized works can be included or excluded`() {
        val only = CategoryRule(includeUncategorized = true)
        assertTrue(only.admits(emptySet()))
        assertFalse(only.admits(setOf("weekly")))
        val never = CategoryRule(excludeUncategorized = true)
        assertFalse(never.admits(emptySet()))
        assertTrue(never.admits(setOf("weekly")))
    }

    @Test
    fun `removing a category drops it from both lists`() {
        val rule = CategoryRule(include = setOf("a", "b"), exclude = setOf("a"))
        assertEquals(CategoryRule(include = setOf("b")), rule.without("a"))
    }

    @Test
    fun `names are trimmed, bounded and compared without case`() {
        assertEquals("Shounen", Category.name("  Shounen "))
        assertEquals(Category("1", "Shounen").key, Category("2", "shounen").key)
        assertThrows<LibraryRuleViolation> { Category.name("   ") }
        assertThrows<LibraryRuleViolation> { Category.name("x".repeat(65)) }
        assertThrows<LibraryRuleViolation> { Category.name("a\u0007b") }
    }
}
