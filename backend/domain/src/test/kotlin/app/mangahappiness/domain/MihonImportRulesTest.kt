package app.mangahappiness.domain

import app.mangahappiness.domain.models.catalog.Chapter
import app.mangahappiness.domain.models.catalog.ChapterNumber
import app.mangahappiness.domain.models.library.Category
import app.mangahappiness.domain.models.mihon.MihonChapterHint
import app.mangahappiness.domain.models.progress.ChapterIdentity
import app.mangahappiness.domain.models.progress.ChapterProgress
import app.mangahappiness.domain.models.progress.ProgressChange
import app.mangahappiness.domain.models.progress.ReadingPosition
import app.mangahappiness.domain.models.progress.ReadingState
import app.mangahappiness.domain.models.source.SourceReference
import app.mangahappiness.domain.services.MihonImportBusinessService
import app.mangahappiness.domain.services.ReadingProgressBusinessService
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class MihonImportRulesTest {
    private fun chapter(
        id: String,
        number: String?,
    ) = Chapter(SourceReference("toon", id, """{"id":"$id"}"""), "work", "Capítulo $number", number)

    private fun progress(
        state: ReadingState,
        page: Int? = null,
    ) = ChapterProgress(
        ChapterIdentity("toon", "work", "c"),
        state,
        page?.let { ReadingPosition(it, 1, it) },
        revision = 1,
        updatedAt = 1,
    )

    private fun merged(
        current: ChapterProgress?,
        read: Boolean,
        page: Long,
    ): Pair<ReadingState, ReadingPosition?>? =
        MihonImportBusinessService.progressChange(current, read, page)?.let { ReadingProgressBusinessService.applied(current, it) }
            ?: current?.let { it.state to it.position }

    @Test
    fun `matches converted IDs first, then unique canonical numbers`() {
        val target = listOf(chapter("a", "1"), chapter("b", "2"), chapter("c", "3"), chapter("c-alt", "3"))
        val hints =
            listOf(
                MihonChapterHint("b", null),
                MihonChapterHint(null, ChapterNumber.ofSource("1")),
                MihonChapterHint(null, ChapterNumber.ofSource("3")),
                MihonChapterHint("gone", ChapterNumber.ofSource("9")),
            )

        assertEquals(mapOf(0 to target[1], 1 to target[0]), MihonImportBusinessService.matchChapters(target, hints))
    }

    @Test
    fun `reads the canonical number from the source, the backup number or the name`() {
        assertEquals(ChapterNumber.ofSource("12.5"), MihonImportBusinessService.number("12.5", -1f, "x"))
        assertEquals(ChapterNumber.ofSource("10.5"), MihonImportBusinessService.number(null, 10.5f, "x"))
        assertEquals(ChapterNumber.ofSource("7"), MihonImportBusinessService.number(null, -1f, "Capítulo 7"))
        assertNull(MihonImportBusinessService.number(null, -1f, "Prólogo"))
    }

    @Test
    fun `merged progress never regresses`() {
        // Server: 10 read, 11 at page 5, 12 untouched. Backup: 10 unread, 11 at page 12, 12 read.
        assertEquals(ReadingState.READ to null, merged(progress(ReadingState.READ), read = false, page = 0))
        assertEquals(ReadingState.READING to ReadingPosition(12, 1, 12), merged(progress(ReadingState.READING, 5), read = false, page = 12))
        assertEquals(ReadingState.READ to null, merged(null, read = true, page = 0))
        // A smaller page keeps the server position; the first page alone is not progress.
        assertEquals(ReadingState.READING to ReadingPosition(9, 1, 9), merged(progress(ReadingState.READING, 9), read = false, page = 3))
        assertNull(MihonImportBusinessService.progressChange(null, read = false, lastPageRead = 0))
        assertEquals(ProgressChange.Mark(true), MihonImportBusinessService.progressChange(progress(ReadingState.UNREAD), true, 0))
    }

    @Test
    fun `categories merge by name without case`() {
        val existing = listOf(Category("1", "lendo"), Category("2", "Completo"))

        assertEquals("1", MihonImportBusinessService.category(existing, " Lendo ")?.id)
        assertNull(MihonImportBusinessService.category(existing, "Pausado"))
    }
}
