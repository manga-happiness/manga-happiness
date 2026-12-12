package app.mangahappiness.domain

import app.mangahappiness.domain.models.catalog.Chapter
import app.mangahappiness.domain.models.progress.ChapterIdentity
import app.mangahappiness.domain.models.progress.ChapterProgress
import app.mangahappiness.domain.models.progress.NextReading
import app.mangahappiness.domain.models.progress.ProgressChange
import app.mangahappiness.domain.models.progress.ReadingPosition
import app.mangahappiness.domain.models.progress.ReadingState
import app.mangahappiness.domain.models.source.SourceReference
import app.mangahappiness.domain.services.ReadingProgressBusinessService
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

class ReadingProgressRulesTest {
    private fun chapter(
        id: String,
        number: String? = id,
    ) = Chapter(SourceReference("toon", id, """{"id":"$id"}"""), "work", "Chapter $id", number)

    private fun progress(
        id: String,
        state: ReadingState,
        updatedAt: Long = 1,
    ) = ChapterIdentity("toon", "work", id) to
        ChapterProgress(
            ChapterIdentity("toon", "work", id),
            state,
            if (state == ReadingState.READING) ReadingPosition(2, 1, 1) else null,
            1,
            updatedAt,
        )

    private val listed = listOf(chapter("3"), chapter("2"), chapter("1"))

    @Test
    fun `history imports only replace entries with strictly newer timestamps`() {
        assertTrue(ReadingProgressBusinessService.newer(null, 200))
        assertTrue(ReadingProgressBusinessService.newer(100, 200))
        assertFalse(ReadingProgressBusinessService.newer(200, 200))
        assertFalse(ReadingProgressBusinessService.newer(200, 100))
        assertFalse(ReadingProgressBusinessService.newer(null, null))
    }

    @Test
    fun `history dates without time use midnight in their own zone`() {
        val zone = ZoneId.of("America/Sao_Paulo")
        assertEquals(
            Instant.parse("2026-11-30T03:00:00Z").toEpochMilli(),
            ReadingProgressBusinessService.atMidnight(LocalDate.of(2026, 11, 30), zone),
        )
        assertNull(ReadingProgressBusinessService.atMidnight(null, zone))
    }

    @Test
    fun `the next action ignores the display order of the list`() {
        val reversed = listed.reversed()
        val read = mapOf(progress("1", ReadingState.READ))
        listOf(listed, reversed).forEach {
            assertEquals("1", (ReadingProgressBusinessService.next(it, emptyMap()) { true } as NextReading.Start).chapter.reference.id)
            assertEquals(
                "2",
                (ReadingProgressBusinessService.next(it, read) { true } as NextReading.Continue).chapter.reference.id,
            )
        }
    }

    @Test
    fun `unreadable chapters are skipped and nothing pending readable is unavailable`() {
        val read = mapOf(progress("1", ReadingState.READ))
        assertEquals(
            "3",
            (ReadingProgressBusinessService.next(listed, read) { it.reference.id != "2" } as NextReading.Continue).chapter.reference.id,
        )
        assertEquals(NextReading.Unavailable, ReadingProgressBusinessService.next(listed, read) { it.reference.id == "1" })
        assertEquals(NextReading.Unavailable, ReadingProgressBusinessService.next(emptyList(), emptyMap()) { true })
        val all = listed.associate { progress(it.reference.id, ReadingState.READ) }
        assertEquals(NextReading.UpToDate, ReadingProgressBusinessService.next(listed, all) { false })
    }

    @Test
    fun `the library summary counts every chapter not read`() {
        assertEquals(3, ReadingProgressBusinessService.summary(listed, emptyMap()) { true }.unread)

        // A partial chapter is still pending, and so is an unreadable one.
        val partial = mapOf(progress("1", ReadingState.READ), progress("2", ReadingState.READING))
        val blocked = ReadingProgressBusinessService.summary(listed, partial) { false }
        assertEquals(NextReading.Unavailable, blocked.next)
        assertEquals(2, blocked.unread)

        val all = listed.associate { progress(it.reference.id, ReadingState.READ) }
        val done = ReadingProgressBusinessService.summary(listed, all) { true }
        assertEquals(NextReading.UpToDate, done.next)
        assertEquals(0, done.unread)
        assertEquals(0, ReadingProgressBusinessService.summary(emptyList(), emptyMap()) { true }.unread)
    }

    @Test
    fun `an unread mark alone is not progress and the latest partial wins`() {
        assertTrue(ReadingProgressBusinessService.next(listed, mapOf(progress("2", ReadingState.UNREAD))) { true } is NextReading.Start)
        val partials = mapOf(progress("1", ReadingState.READING, 5), progress("3", ReadingState.READING, 9))
        val next = ReadingProgressBusinessService.next(listed, partials) { true } as NextReading.Continue
        assertEquals("3", next.chapter.reference.id)
        assertEquals(ReadingPosition(2, 1, 1), next.position)
    }

    @Test
    fun `changes keep read chapters read and skip what is already recorded`() {
        val position = ReadingPosition(4, 1, 3)
        val read = progress("1", ReadingState.READ).second
        assertNull(ReadingProgressBusinessService.applied(read, ProgressChange.Position(position)))
        assertNull(ReadingProgressBusinessService.applied(read, ProgressChange.Complete))
        assertEquals(ReadingState.UNREAD to null, ReadingProgressBusinessService.applied(read, ProgressChange.Mark(false)))
        assertNull(ReadingProgressBusinessService.applied(null, ProgressChange.Mark(false)))
        assertEquals(ReadingState.READING to position, ReadingProgressBusinessService.applied(null, ProgressChange.Position(position)))
    }

    @Test
    fun `equivalents need every chapter numbered and a unique number on both sides`() {
        val target =
            listOf(
                Chapter(SourceReference("flix", "a", "{}"), "7", "A", "1.0"),
                Chapter(SourceReference("flix", "b", "{}"), "7", "B", "2"),
            )
        val found = ReadingProgressBusinessService.equivalents(listed, target)
        assertEquals(ChapterIdentity("flix", "7", "a"), found[ChapterIdentity("toon", "work", "1")])
        assertEquals(2, found.size)
        assertTrue(ReadingProgressBusinessService.equivalents(listed + chapter("x", "Extra"), target).isEmpty())
        val repeated = target + Chapter(SourceReference("flix", "c", "{}"), "7", "C", "2")
        assertEquals(setOf(ChapterIdentity("toon", "work", "1")), ReadingProgressBusinessService.equivalents(listed, repeated).keys)
    }
}
