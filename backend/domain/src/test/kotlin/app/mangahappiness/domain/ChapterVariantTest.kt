package app.mangahappiness.domain

import app.mangahappiness.domain.models.catalog.Chapter
import app.mangahappiness.domain.models.source.SourceReference
import app.mangahappiness.domain.services.ChapterVariantBusinessService
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class ChapterVariantTest {
    private fun chapter(
        id: String,
        name: String,
        number: String?,
    ) = Chapter(SourceReference("toon", id, """{"id":"$id"}"""), "opm", name, number)

    /** Newest first, as TaoSect lists them. */
    private val listed =
        listOf(
            chapter("c225", "Capítulo 225", "225"),
            chapter("c224v2", "Capítulo 224v2", "224"),
            chapter("c224", "Capítulo 224", "224"),
            chapter("c223", "Capítulo 223", "223"),
            chapter("extra", "Extra", null),
            chapter("extra2", "Extra 2", null),
        )

    @Test
    fun `variants of one number form one group shown as the latest name without downloads`() {
        val groups = ChapterVariantBusinessService.groups(listed)
        assertEquals(listOf("c225", "c224v2", "c223", "extra", "extra2"), groups.map { it.shown.reference.id })
        val group = groups[1]
        assertEquals("c224v2", group.latest.reference.id)
        assertEquals(listOf("c224"), group.others.map { it.reference.id })
        assertEquals(
            listOf("c225", "c224v2", "c223", "extra", "extra2"),
            ChapterVariantBusinessService.collapsed(groups).map { it.reference.id },
        )
    }

    @Test
    fun `later variants win in natural order and the source must still list the latest`() {
        val variants =
            listOf(chapter("a", "Capítulo 50v9", "50"), chapter("b", "Capítulo 50v10", "50"), chapter("c", "Capítulo 50", "50"))
        assertEquals(
            "b",
            ChapterVariantBusinessService
                .groups(variants)
                .single()
                .latest.reference.id,
        )
        val gone = ChapterVariantBusinessService.groups(variants, available = { it.reference.id != "b" }).single()
        assertEquals("a", gone.latest.reference.id)
    }

    @Test
    fun `a downloaded variant is shown, the most recent download first, and the one read keeps its place`() {
        val downloads = mapOf("c224" to 10L)
        val groups = ChapterVariantBusinessService.groups(listed, downloadedAt = { downloads[it.reference.id] })
        assertEquals("c224", groups[1].shown.reference.id)
        assertEquals("c224v2", groups[1].latest.reference.id)

        val both = mapOf("c224" to 10L, "c224v2" to 20L)
        assertEquals(
            "c224v2",
            ChapterVariantBusinessService
                .groups(listed, downloadedAt = { both[it.reference.id] })[1]
                .shown.reference.id,
        )

        val reading = ChapterVariantBusinessService.collapsed(ChapterVariantBusinessService.groups(listed), reading = "c224")
        assertEquals(listOf("c225", "c224", "c223", "extra", "extra2"), reading.map { it.reference.id })
    }
}
