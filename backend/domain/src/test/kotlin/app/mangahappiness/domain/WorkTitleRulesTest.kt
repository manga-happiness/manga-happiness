package app.mangahappiness.domain

import app.mangahappiness.domain.models.catalog.Manga
import app.mangahappiness.domain.models.library.LibraryRuleViolation
import app.mangahappiness.domain.models.library.WorkMetadataEdit
import app.mangahappiness.domain.models.library.WorkTitle
import app.mangahappiness.domain.models.library.WorkTitleOrigin.MANUAL
import app.mangahappiness.domain.models.library.WorkTitleOrigin.SOURCE
import app.mangahappiness.domain.models.source.SourceReference
import app.mangahappiness.domain.services.WorkTitleBusinessService
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class WorkTitleRulesTest {
    private fun source(
        title: String,
        vararg others: String,
    ) = Manga(SourceReference("s", "m", "{}"), title, alternateTitles = others.toList())

    private fun edit(
        vararg titles: String,
        title: String? = null,
    ) = WorkMetadataEdit(title, null, titles.toList())

    private fun edited(
        current: List<WorkTitle>,
        source: Manga,
        edit: WorkMetadataEdit,
        before: String = source.title,
    ) = WorkTitleBusinessService.edited(current, source, before, edit.title ?: source.title, edit)

    @Test
    fun `names compare without case accents or typographic marks`() {
        assertEquals("academy's genius - pokemon", WorkTitleBusinessService.folded("ACADÉMY\u2019S Genius \u2014 Pokémon"))
    }

    @Test
    fun `the names of a source keep each one once within the limits`() {
        val informed = WorkTitleBusinessService.informed(listOf(" Solo ", "SOLO", "", "  ", "x".repeat(501)) + (1..200).map { "Name $it" })
        assertEquals("Solo", informed.first())
        assertEquals(100, informed.size)
        assertTrue(informed.none { it.length > 500 || it.isBlank() })
    }

    @Test
    fun `a refresh follows the source and never touches what people added or removed`() {
        val first = WorkTitleBusinessService.fromSource(emptyList(), source("Solo", "Na Honjaman", "Old"))
        assertEquals(listOf("Na Honjaman", "Old"), WorkTitleBusinessService.visible(first, "Solo"))

        val curated = edited(first, source("Solo", "Na Honjaman", "Old"), edit("Old", "Mine"))
        assertEquals(listOf("Old", "Mine"), WorkTitleBusinessService.visible(curated, "Solo"))

        val next = WorkTitleBusinessService.fromSource(curated, source("Solo", "NA HONJAMAN", "New"))
        assertEquals(listOf("New", "Mine"), WorkTitleBusinessService.visible(next, "Solo"))
        assertTrue(next.contains(WorkTitle("Na Honjaman", SOURCE, removed = true)))
        assertEquals(next, WorkTitleBusinessService.fromSource(next, source("Solo", "NA HONJAMAN", "New")))
    }

    @Test
    fun `a removed name comes back only when a person adds it`() {
        val source = source("Solo", "Other")
        val removed = edited(emptyList(), source, edit())
        assertEquals(emptyList<String>(), WorkTitleBusinessService.visible(removed, "Solo"))
        val again = edited(removed, source, edit("other"))
        assertEquals(listOf("other"), WorkTitleBusinessService.visible(again, "Solo"))
        // Removed again, it is remembered although a person had added it: the source still informs it.
        val gone = edited(again, source, edit())
        assertEquals(emptyList<String>(), WorkTitleBusinessService.visible(WorkTitleBusinessService.fromSource(gone, source), "Solo"))
    }

    @Test
    fun `renaming keeps the previous name and the source's as alternative ones`() {
        val source = source("Ore dake")
        val renamed = edited(emptyList(), source, edit(title = "Solo Leveling"))
        assertEquals(listOf("Ore dake"), WorkTitleBusinessService.visible(renamed, "Solo Leveling"))
        val twice = edited(renamed, source, edit("Ore dake", title = "Third"), before = "Solo Leveling")
        assertEquals(listOf("Ore dake", "Solo Leveling"), WorkTitleBusinessService.visible(twice, "Third"))
        // Back to the source's name: it is the shown one again and the chosen ones keep finding the work.
        val back = edited(twice, source, edit("Ore dake", "Solo Leveling"), before = "Third")
        assertEquals(listOf("Solo Leveling", "Third"), WorkTitleBusinessService.visible(back, "Ore dake"))
        // The previous name stays even when the source later changes its own.
        assertTrue(
            WorkTitleBusinessService
                .visible(
                    WorkTitleBusinessService.fromSource(renamed, source("Another")),
                    "Solo Leveling",
                ).contains("Ore dake"),
        )
    }

    @Test
    fun `an alternative name that becomes the shown one is neither lost nor listed`() {
        val source = source("Ore dake", "Solo Leveling")
        val chosen = edited(emptyList(), source, edit(title = "Solo Leveling"))
        assertEquals(listOf("Ore dake"), WorkTitleBusinessService.visible(chosen, "Solo Leveling"))
        val back = edited(chosen, source, edit("Ore dake"), before = "Solo Leveling")
        assertEquals(listOf("Solo Leveling"), WorkTitleBusinessService.visible(back, "Ore dake"))
    }

    @Test
    fun `a migration replaces only the names of the source`() {
        val before = edited(emptyList(), source("Work", "Nome A"), edit("Nome A", "Nome B"))
        val after = WorkTitleBusinessService.renamed(WorkTitleBusinessService.fromSource(before, source("Work", "Nome C")), "Work", "Work")
        assertEquals(listOf("Nome C", "Nome B"), WorkTitleBusinessService.visible(after, "Work"))
        val adopted =
            WorkTitleBusinessService.renamed(
                WorkTitleBusinessService.fromSource(before, source("Next", "Nome C")),
                "Work",
                "Next",
            )
        assertEquals(listOf("Nome C", "Nome B", "Work"), WorkTitleBusinessService.visible(adopted, "Next"))
    }

    @Test
    fun `a repeated name is added once and the limits are refused`() {
        val source = source("Solo")
        assertEquals(
            listOf(WorkTitle("Solo", SOURCE), WorkTitle("Mine", MANUAL)),
            edited(emptyList(), source, edit("Mine", " MINE ", "Solo")),
        )
        assertThrows(LibraryRuleViolation::class.java) {
            edited(emptyList(), source, edit(*(1..101).map { "N$it" }.toTypedArray()))
        }
        val full = edited(emptyList(), source, edit(*(1..100).map { "N$it" }.toTypedArray()))
        // The previous name is kept even on a full list, which stays editable.
        val renamed = edited(full, source, edit(*(1..100).map { "N$it" }.toTypedArray(), title = "Other"))
        assertEquals(101, WorkTitleBusinessService.visible(renamed, "Other").size)
        listOf(
            WorkMetadataEdit(" ", null, emptyList()),
            WorkMetadataEdit("x".repeat(501), null, emptyList()),
            WorkMetadataEdit(null, "x".repeat(20_001), emptyList()),
            WorkMetadataEdit(null, null, listOf(" ")),
            WorkMetadataEdit(null, null, listOf("x".repeat(501))),
        ).forEach { invalid -> assertThrows(LibraryRuleViolation::class.java) { WorkTitleBusinessService.validate(invalid) } }
        WorkTitleBusinessService.validate(WorkMetadataEdit("x", "", emptyList()))
    }
}
