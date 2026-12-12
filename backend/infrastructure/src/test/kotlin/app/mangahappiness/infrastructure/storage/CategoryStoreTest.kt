package app.mangahappiness.infrastructure.storage

import app.mangahappiness.application.AutomationFailure
import app.mangahappiness.application.services.CategoryService
import app.mangahappiness.application.stores.CategoryStore
import app.mangahappiness.domain.models.catalog.CatalogSnapshot
import app.mangahappiness.domain.models.catalog.Chapter
import app.mangahappiness.domain.models.catalog.Manga
import app.mangahappiness.domain.models.catalog.MangaDetails
import app.mangahappiness.domain.models.library.CategoryRule
import app.mangahappiness.domain.models.library.CategoryUse
import app.mangahappiness.domain.models.library.LibraryRuleViolation
import app.mangahappiness.domain.models.source.SourceReference
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path

@WithPersistence
class CategoryStoreTest {
    @TempDir lateinit var directory: Path

    private fun work(id: String) =
        CatalogSnapshot(
            MangaDetails(
                Manga(SourceReference("toon", id, """{"id":"$id"}"""), "Obra $id"),
                listOf(Chapter(SourceReference("toon", "$id-1", """{"id":"$id-1"}"""), id, "Capítulo 1", "1")),
                "fixture-a",
            ),
            1,
        )

    private inner class Context {
        val database = PersistenceFixture(directory.resolve("categories.sqlite")).also { it.installFixtureSource("toon") }
        val store = database.bean<CategoryStore>()
        val library = libraryRepository(database)
        val service = CategoryService(store, library)
    }

    @Test
    fun `names are unique without case and renames keep that rule`() {
        val context = Context()
        val weekly = context.service.create(" Semanal ")
        assertEquals("Semanal", weekly.name)
        assertEquals(AutomationFailure.CATEGORY_NAME_TAKEN, assertThrows<AutomationFailure> { context.service.create("semanal") }.code)
        val paused = context.service.create("Pausado")
        assertEquals(
            AutomationFailure.CATEGORY_NAME_TAKEN,
            assertThrows<AutomationFailure> { context.service.rename(paused.id, "SEMANAL") }.code,
        )
        assertEquals("SEMANAL", context.service.rename(weekly.id, "SEMANAL").name)
        assertThrows<LibraryRuleViolation> { context.service.create("  ") }
        assertEquals(listOf("Pausado", "SEMANAL"), context.service.categories().map { it.name })
    }

    @Test
    fun `works take several categories and lose them with the work or the category`() {
        val context = Context()
        val a = context.library.add(work("a"))
        val b = context.library.add(work("b"))
        val weekly = context.service.create("Semanal")
        val reading = context.service.create("Lendo")
        context.service.assign(a.libraryId, setOf(weekly.id, reading.id))
        context.service.assign(b.libraryId, setOf(weekly.id))
        assertEquals(setOf(weekly.id, reading.id), context.service.categoriesOf(a.libraryId))
        assertEquals(
            AutomationFailure.CATEGORY_NOT_FOUND,
            assertThrows<AutomationFailure> {
                context.service.assign(a.libraryId, setOf("missing"))
            }.code,
        )
        assertEquals(
            AutomationFailure.LIBRARY_NOT_FOUND,
            assertThrows<AutomationFailure> {
                context.service.assign("lib-missing", emptySet())
            }.code,
        )

        context.library.removeById(b.libraryId)
        assertEquals(mapOf(a.libraryId to setOf(weekly.id, reading.id)), context.service.memberships())
        context.service.remove(reading.id)
        assertEquals(setOf(weekly.id), context.service.categoriesOf(a.libraryId))
    }

    @Test
    fun `removing a category takes it out of every rule`() {
        val context = Context()
        val weekly = context.service.create("Semanal")
        val paused = context.service.create("Pausado")
        val rule = CategoryRule(include = setOf(weekly.id), exclude = setOf(paused.id), excludeUncategorized = true)
        assertEquals(rule, context.service.saveRule(CategoryUse.DOWNLOAD.key, rule))
        context.service.remove(paused.id)
        assertEquals(CategoryRule(include = setOf(weekly.id), excludeUncategorized = true), context.service.rule(CategoryUse.DOWNLOAD.key))
        assertEquals(CategoryRule.ALL, context.service.rule(CategoryUse.REMOVAL.key))
        assertThrows<AutomationFailure> { context.service.saveRule(CategoryUse.CHECK.key, CategoryRule(include = setOf("missing"))) }
    }

    @Test
    fun `a work's rule follows its categories`() {
        val context = Context()
        val a = context.library.add(work("a"))
        val paused = context.service.create("Pausado")
        context.service.saveRule(CategoryUse.CHECK.key, CategoryRule(exclude = setOf(paused.id)))
        assertTrue(context.service.admits(CategoryUse.CHECK.key, a.libraryId))
        context.service.assign(a.libraryId, setOf(paused.id))
        assertFalse(context.service.admits(CategoryUse.CHECK.key, a.libraryId))
    }
}
