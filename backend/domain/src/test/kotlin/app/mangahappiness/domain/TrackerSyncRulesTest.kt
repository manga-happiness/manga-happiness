package app.mangahappiness.domain

import app.mangahappiness.domain.models.catalog.Chapter
import app.mangahappiness.domain.models.progress.ChapterIdentity
import app.mangahappiness.domain.models.progress.ChapterProgress
import app.mangahappiness.domain.models.progress.ReadingState
import app.mangahappiness.domain.models.source.SourceReference
import app.mangahappiness.domain.models.tracker.AggregateSyncPlan
import app.mangahappiness.domain.services.TrackerSyncBusinessService
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class TrackerSyncRulesTest {
    private fun chapter(
        number: String?,
        id: String = "c-$number",
    ) = Chapter(SourceReference("toon", id, """{"id":"$id"}"""), "work", "Chapter $number", number)

    /** Sources list newest first. */
    private fun listed(vararg numbers: String?) = numbers.map { chapter(it) }.reversed()

    private fun read(
        vararg chapters: Chapter,
        state: ReadingState = ReadingState.READ,
    ) = chapters.associate {
        val identity = ChapterIdentity("toon", "work", it.reference.id)
        identity to ChapterProgress(identity, state, null, 1, 1)
    }

    private fun ids(vararg numbers: String) = numbers.map { ChapterIdentity("toon", "work", "c-$it") }

    @Test
    fun `a tracker behind continuous local reading is raised`() {
        val chapters = listed(*(1..20).map(Int::toString).toTypedArray())
        val plan = TrackerSyncBusinessService.aggregate(chapters, read(*chapters.toTypedArray()), 15)
        assertEquals(AggregateSyncPlan(20, send = 20), plan)
    }

    @Test
    fun `a tracker ahead marks read the unread chapters it covers, a manually unread one included`() {
        val chapters = listed(*(1..22).map(Int::toString).toTypedArray())
        val readOnes = chapters.filter { it.number!!.toInt() <= 17 }
        val progress = read(*readOnes.toTypedArray()) + read(chapter("18"), state = ReadingState.UNREAD)
        val plan = TrackerSyncBusinessService.aggregate(chapters, progress, 20)
        assertEquals(17, plan.local)
        assertEquals(ids("18", "19", "20"), plan.markRead)
        assertEquals(null, plan.send)
    }

    @Test
    fun `an isolated read chapter after a gap does not raise the counter`() {
        val chapters = listed(*(1..20).map(Int::toString).toTypedArray())
        val progress = read(*chapters.filter { it.number!!.toInt() <= 15 || it.number == "20" }.toTypedArray())
        assertEquals(AggregateSyncPlan(15, send = 15), TrackerSyncBusinessService.aggregate(chapters, progress, 10))
    }

    @Test
    fun `decimal chapters never round the counter up and a chapter without a number stops the run`() {
        val chapters = listed("1", "2", "2.5", "Extra", "3")
        val all = read(*chapters.toTypedArray())
        assertEquals(AggregateSyncPlan(2, send = 2), TrackerSyncBusinessService.aggregate(chapters, all, 0))
        // Importing stops at the unnumbered chapter: 3 is beyond it.
        val none = TrackerSyncBusinessService.aggregate(chapters, emptyMap(), 3)
        assertEquals(ids("1", "2", "2.5"), none.markRead)
    }

    @Test
    fun `a numbering restart changes nothing and equal sides do nothing`() {
        val restarted = listed("1", "2", "3", "1", "2")
        val plan = TrackerSyncBusinessService.aggregate(restarted, read(*restarted.toTypedArray()), 0)
        assertTrue(plan.ambiguous)
        assertEquals(null, plan.send)
        assertTrue(plan.markRead.isEmpty())
        val chapters = listed("1", "2")
        assertEquals(AggregateSyncPlan(2), TrackerSyncBusinessService.aggregate(chapters, read(*chapters.toTypedArray()), 2))
        assertEquals(AggregateSyncPlan(0), TrackerSyncBusinessService.aggregate(emptyList(), emptyMap(), 0))
    }

    @Test
    fun `a counter set by hand marks numbered chapters read up to it and unread after it`() {
        val chapters = listed("1", "2", "2.5", "3", null, "4")
        val progress = read(*chapters.filter { it.number != "1" }.toTypedArray())
        val plan = TrackerSyncBusinessService.manual(chapters, progress, 2)!!
        assertEquals(ids("1"), plan.markRead)
        assertEquals(ids("2.5", "3", "4"), plan.markUnread.sortedBy { it.chapterId })
        assertEquals(null, TrackerSyncBusinessService.manual(listed("1", "2", "1"), emptyMap(), 1), "a numbering restart changes nothing")
    }

    @Test
    fun `only a whole chapter number can be the last chapter of a counter`() {
        val chapters = listed("0", "1", "9.5", "10.0", null)
        assertEquals(10, TrackerSyncBusinessService.counterOf(chapters, chapters.first { it.number == "10.0" }))
        assertEquals(1, TrackerSyncBusinessService.counterOf(chapters, chapters.first { it.number == "1" }))
        assertEquals(null, TrackerSyncBusinessService.counterOf(chapters, chapters.first { it.number == "9.5" }))
        assertEquals(null, TrackerSyncBusinessService.counterOf(chapters, chapters.first { it.number == "0" }))
        assertEquals(null, TrackerSyncBusinessService.counterOf(chapters, chapters.first { it.number == null }))
        val restarted = listed("1", "2", "1")
        assertEquals(null, TrackerSyncBusinessService.counterOf(restarted, restarted.first()), "a numbering restart sends nothing")
    }

    @Test
    fun `a decimal chapter read last counts only by its integer part`() {
        val chapters = listed("9", "10", "10.5", "11")
        val readOnes = chapters.filter { it.number != "11" }
        val plan = TrackerSyncBusinessService.aggregate(chapters, read(*readOnes.toTypedArray()), 0)
        assertEquals(AggregateSyncPlan(10, send = 10), plan)
    }

    @Test
    fun `comma separated numbers are read as decimals`() {
        val chapters = listed("1", "1,5", "2")
        val plan = TrackerSyncBusinessService.aggregate(chapters, read(*chapters.toTypedArray()), 0)
        assertEquals(AggregateSyncPlan(2, send = 2), plan)
    }
}
