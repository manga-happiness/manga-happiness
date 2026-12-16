package app.mangahappiness.domain

import app.mangahappiness.domain.models.catalog.Chapter
import app.mangahappiness.domain.models.source.SourceReference
import app.mangahappiness.domain.services.ChapterListBusinessService
import app.mangahappiness.domain.services.ChapterReleaseBusinessService
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime

class ChapterReleaseTest {
    private val zone = ZoneId.of("America/Sao_Paulo")
    private val obtained = ZonedDateTime.of(2026, 12, 5, 12, 0, 0, 0, zone).toInstant().toEpochMilli()

    private fun chapter(
        id: String,
        number: String,
        uploadedAt: String? = null,
    ) = Chapter(SourceReference("toon", id, """{"id":"$id"}"""), "w", "Capítulo $number", number, uploadedAt)

    @Test
    fun `the date the source informed wins, seen in the server zone`() {
        assertEquals(LocalDate.of(2026, 12, 3), ChapterReleaseBusinessService.releaseDate("2026-12-03T10:00:00Z", obtained, zone))
        assertEquals(LocalDate.of(2026, 12, 2), ChapterReleaseBusinessService.releaseDate("2026-12-03T01:00:00Z", obtained, zone))
        assertEquals(LocalDate.of(2026, 12, 3), ChapterReleaseBusinessService.releaseDate("2026-12-03", obtained, zone))
    }

    @Test
    fun `without an informed date the day the chapter was obtained is used`() {
        val day = LocalDate.of(2026, 12, 5)
        assertEquals(day, ChapterReleaseBusinessService.releaseDate(null, obtained, zone))
        assertEquals(day, ChapterReleaseBusinessService.releaseDate("  ", obtained, zone))
        assertEquals(day, ChapterReleaseBusinessService.releaseDate("ontem", obtained, zone))
        assertEquals(day, ChapterReleaseBusinessService.releaseDate("1970-01-01T00:00:00Z", obtained, zone))
    }

    @Test
    fun `the date is fixed when the chapter enters the list`() {
        val first =
            ChapterListBusinessService.merge(
                emptyList(),
                listOf(chapter("c52", "52")),
                "Obra",
                obtained,
                baseline = true,
                zone = zone,
            )
        val later = obtained + 3 * 86_400_000L
        val again =
            ChapterListBusinessService.merge(
                first.chapters,
                listOf(chapter("c52", "52", "2026-12-07T10:00:00Z")),
                "Obra",
                later,
                zone = zone,
            )
        assertEquals(LocalDate.of(2026, 12, 5), again.chapters.single().releaseDate)
    }

    @Test
    fun `a repost keeps the date of the chapter it replaces`() {
        val first =
            ChapterListBusinessService.merge(
                emptyList(),
                listOf(chapter("a50", "50", "2026-12-01T12:00:00Z")),
                "Obra",
                obtained,
                baseline = true,
                zone = zone,
            )
        val repost =
            ChapterListBusinessService.merge(
                first.chapters,
                listOf(chapter("b50", "50", "2026-12-09T12:00:00Z")),
                "Obra",
                obtained,
                zone = zone,
            )
        assertEquals(mapOf("a50" to "b50"), repost.reposts)
        assertEquals(LocalDate.of(2026, 12, 1), repost.chapters.first { it.id == "b50" }.releaseDate)
    }

    @Test
    fun `a new chapter takes the date its source informed`() {
        val first =
            ChapterListBusinessService.merge(
                emptyList(),
                listOf(chapter("c50", "50")),
                "Obra",
                obtained,
                baseline = true,
                zone = zone,
            )
        val next =
            ChapterListBusinessService.merge(
                first.chapters,
                listOf(chapter("c51", "51", "2026-12-04T12:00:00Z"), chapter("c50", "50")),
                "Obra",
                obtained,
                zone = zone,
            )
        assertEquals(LocalDate.of(2026, 12, 4), next.chapters.first { it.id == "c51" }.releaseDate)
    }
}
