package app.mangahappiness.domain

import app.mangahappiness.domain.models.catalog.Chapter
import app.mangahappiness.domain.models.library.LibraryChapter
import app.mangahappiness.domain.models.source.SourceReference
import app.mangahappiness.domain.services.ChapterListBusinessService
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.LocalDate

class ChapterListMergeTest {
    private fun chapter(
        id: String,
        number: String? = id,
        name: String = "Capítulo ${number ?: id}",
    ) = Chapter(SourceReference("toon", id, """{"id":"$id"}"""), "work", name, number)

    /** A durable list as the merge would have produced it at [at]. */
    private fun durable(
        vararg chapters: Chapter,
        at: Long = 10,
    ) = ChapterListBusinessService.merge(emptyList(), chapters.toList(), "Obra", at, baseline = true).chapters

    private fun merge(
        previous: List<LibraryChapter>,
        vararg incoming: Chapter,
    ) = ChapterListBusinessService.merge(previous, incoming.toList(), "Obra", 20)

    @Test
    fun `a baseline lists everything without discoveries`() {
        val result = ChapterListBusinessService.merge(emptyList(), listOf(chapter("2"), chapter("1")), "Obra", 5, baseline = true)
        assertEquals(listOf("2", "1"), result.chapters.map { it.id })
        assertTrue(result.discovered.isEmpty())
        assertTrue(result.chapters.all { it.availableAtSource && it.firstSeenAt == 5L })
    }

    @Test
    fun `a new chapter is discovered and keeps its canonical number`() {
        val result = merge(durable(chapter("50"), chapter("49")), chapter("51", "51,0"), chapter("50"), chapter("49"))
        assertEquals(listOf("51"), result.discovered.map { it.reference.id })
        assertEquals(
            "51",
            result.discovered
                .single()
                .canonicalNumber
                ?.text,
        )
        assertEquals(20L, result.chapters.first().firstSeenAt)
        assertEquals(10L, result.chapters.last().firstSeenAt)
        assertEquals(20L, result.chapters.last().lastSeenAt)
    }

    @Test
    fun `a chapter missing from the source is kept as unavailable in its place`() {
        val result = merge(durable(chapter("13"), chapter("12"), chapter("11")), chapter("13"), chapter("11"))
        assertEquals(listOf("13", "12", "11"), result.chapters.map { it.id })
        val kept = result.chapters[1]
        assertFalse(kept.availableAtSource)
        assertNull(kept.supersededBy)
        assertEquals(listOf("12"), result.vanished)
        assertTrue(result.discovered.isEmpty())
    }

    @Test
    fun `a chapter that comes back is available again and not new`() {
        val vanished = merge(durable(chapter("13"), chapter("12")), chapter("13")).chapters
        val result = merge(vanished, chapter("13"), chapter("12"))
        assertTrue(result.chapters.all { it.availableAtSource })
        assertEquals(listOf("12"), result.reappeared)
        assertTrue(result.discovered.isEmpty())
    }

    @Test
    fun `names and numbers of listed chapters are updated`() {
        val result = merge(durable(chapter("1", "1", "Old")), chapter("1", "1", "New"))
        assertEquals(
            "New",
            result.chapters
                .single()
                .chapter.name,
        )
    }

    @Test
    fun `a repost in the same refresh replaces the vanished chapter`() {
        val previous = durable(chapter("A", "50"), chapter("x49", "49"))
        val result = merge(previous, chapter("B", "50"), chapter("x49", "49"))
        assertEquals(mapOf("A" to "B"), result.reposts)
        assertTrue(result.discovered.isEmpty())
        val replacement = result.chapters.first { it.id == "B" }
        val replaced = result.chapters.first { it.id == "A" }
        assertEquals(10L, replacement.firstSeenAt)
        assertEquals("B", replaced.supersededBy)
        assertFalse(replaced.availableAtSource)
        assertEquals(listOf("B", "A", "x49"), result.chapters.map { it.id })
    }

    @Test
    fun `a chapter that reappears in a later refresh is new`() {
        val first = merge(durable(chapter("A", "50"), chapter("x49", "49")), chapter("x49", "49")).chapters
        val result = merge(first, chapter("B", "50"), chapter("x49", "49"))
        assertTrue(result.reposts.isEmpty())
        assertEquals(listOf("B"), result.discovered.map { it.reference.id })
        assertNull(result.chapters.first { it.id == "A" }.supersededBy)
    }

    @Test
    fun `chapters without a number are never paired`() {
        val previous = durable(chapter("A", null, "Prólogo"))
        val result = merge(previous, chapter("B", null, "Epílogo"))
        assertTrue(result.reposts.isEmpty())
        assertEquals(listOf("B"), result.discovered.map { it.reference.id })
        assertFalse(result.chapters.first { it.id == "A" }.availableAtSource)
    }

    @Test
    fun `equal numbers are paired one to one in source order`() {
        val previous = durable(chapter("A1", "7"), chapter("A2", "7"))
        val result = merge(previous, chapter("B1", "7"), chapter("B2", "7"), chapter("B3", "7"))
        assertEquals(mapOf("A1" to "B1", "A2" to "B2"), result.reposts)
        assertEquals(listOf("B3"), result.discovered.map { it.reference.id })
    }

    @Test
    fun `duplicated incoming identities are listed once`() {
        val result = merge(durable(chapter("1")), chapter("2"), chapter("2"), chapter("1"))
        assertEquals(listOf("2", "1"), result.chapters.map { it.id })
        assertEquals(1, result.discovered.size)
    }

    @Test
    fun `a new chapter gets a key of its own and a chapter seen again keeps it`() {
        val first = durable(chapter("2"), chapter("1"))
        assertTrue(first.all { it.key != null })
        assertEquals(2, first.mapNotNull { it.key }.distinct().size)
        val again = merge(first, chapter("3"), chapter("2"), chapter("1"))
        assertEquals(first.map { it.key }, again.chapters.drop(1).map { it.key })
        val added = again.chapters.first().key
        assertTrue(added != null && added !in first.map { it.key })
    }

    @Test
    fun `a repost takes the key of the chapter it replaced`() {
        val before = durable(chapter("a", "50"))
        val result = merge(before, chapter("b", "50"))
        val replacement = result.chapters.single { it.id == "b" }
        val replaced = result.chapters.single { it.id == "a" }
        assertEquals(before.single().key, replacement.key)
        assertEquals(replacement.key, replaced.key)
        assertEquals("b", replaced.supersededBy)
    }

    @Test
    fun `a repost of a repost keeps one key for the three versions`() {
        val once = merge(durable(chapter("a", "50")), chapter("b", "50")).chapters
        val twice = ChapterListBusinessService.merge(once, listOf(chapter("c", "50")), "Obra", 30).chapters
        assertEquals(1, twice.map { it.key }.distinct().size)
        assertEquals(listOf("c"), twice.filter { !it.superseded }.map { it.id })
    }

    @Test
    fun `a source changing the ID of every chapter keeps every key`() {
        val before = durable(chapter("obra/cap-3", "3"), chapter("obra/cap-2", "2"), chapter("obra/cap-1", "1"))
        val result = merge(before, chapter("cap-3", "3"), chapter("cap-2", "2"), chapter("cap-1", "1"))
        assertTrue(result.discovered.isEmpty())
        val keys = before.associate { it.id.removePrefix("obra/") to it.key }
        result.chapters.filter { !it.superseded }.forEach { assertEquals(keys.getValue(it.id), it.key) }
        assertEquals(6, result.chapters.size)
    }

    @Test
    fun `a previous version listed again next to its replacement becomes its own chapter`() {
        val reposted = merge(durable(chapter("a", "50")), chapter("b", "50")).chapters
        val key = reposted.first().key
        val back = ChapterListBusinessService.merge(reposted, listOf(chapter("b", "50"), chapter("a", "50")), "Obra", 30).chapters
        assertEquals(key, back.single { it.id == "b" }.key)
        val returned = back.single { it.id == "a" }
        assertNull(returned.supersededBy)
        assertTrue(returned.key != null && returned.key != key)
    }

    @Test
    fun `chapters without a number are never paired and get new keys`() {
        val before = durable(chapter("extra", null, "Extra"))
        val result = merge(before, chapter("special", null, "Especial"))
        assertTrue(result.chapters.none { it.superseded })
        assertEquals(
            2,
            result.chapters
                .map { it.key }
                .distinct()
                .size,
        )
    }

    @Test
    fun `chapters stored without a key take the key at the end of their chain`() {
        val stored =
            listOf(
                LibraryChapter(chapter("c", "50"), 1, 1, key = "key-c"),
                LibraryChapter(chapter("b", "50"), 1, 1, false, "c"),
                LibraryChapter(chapter("a", "50"), 1, 1, false, "b"),
                LibraryChapter(chapter("x", "1"), 1, 1),
            )
        var drawn = 0
        val keyed = ChapterListBusinessService.withKeys(stored) { "new-${++drawn}" }
        assertEquals(listOf("key-c", "key-c", "key-c", "new-1"), keyed.map { it.key })
    }

    @Test
    fun `a local chapter merges into the source chapter of its number and hands over only its key`() {
        val local =
            LibraryChapter(
                Chapter(SourceReference("toon", "local-1", """{"local":true}"""), "work", "Imported 5", "5"),
                1,
                1,
                availableAtSource = false,
                key = "key-local",
                releaseDate = LocalDate.of(2020, 1, 1),
                local = true,
            )
        val previous = durable(chapter("4")) + local
        val result = merge(previous, chapter("5"), chapter("4"))
        val merged = result.chapters.single { it.id == "5" }
        assertEquals("key-local", merged.key)
        assertEquals(20L, merged.firstSeenAt)
        assertNotEquals(local.releaseDate, merged.releaseDate)
        // Not new: the user already has it, so nothing is discovered or downloaded for it.
        assertTrue(result.discovered.isEmpty())
        assertEquals(mapOf("local-1" to "5"), result.reposts)
        val kept = result.chapters.single { it.id == "local-1" }
        assertTrue(kept.local)
        assertFalse(kept.availableAtSource)
        assertEquals("5", kept.supersededBy)

        // A baseline (a migration) merges it too.
        val baseline = ChapterListBusinessService.merge(listOf(local), listOf(chapter("5")), "Obra", 30, baseline = true)
        assertEquals("key-local", baseline.chapters.single { it.id == "5" }.key)

        // Without that number at the source it stays as it is and never counts as vanished.
        val alone = merge(previous, chapter("4"))
        assertTrue(alone.vanished.isEmpty())
        assertNull(alone.chapters.single { it.id == "local-1" }.supersededBy)
        assertEquals("key-local", alone.chapters.single { it.id == "local-1" }.key)

        // Moved to another source work, it keeps its key and is merged again by the new list.
        val moved = ChapterListBusinessService.keptLocals(listOf(kept), SourceReference("other", "work-2", "{}")).single()
        assertEquals(listOf("other", "work-2"), listOf(moved.chapter.reference.sourceId, moved.chapter.mangaId))
        assertNull(moved.supersededBy)
        assertEquals("key-local", moved.key)
        assertTrue(moved.local)
    }

    private fun keys(chapters: List<LibraryChapter>) = chapters.associate { it.id to it.key }

    @Test
    fun `the first list after a migration keeps the keys of the numbers the work had`() {
        val previous = durable(chapter("a3", "3"), chapter("a2", "2"), chapter("a1", "1"), chapter("extra", null, "Extra"))
        val next =
            durable(
                chapter("b4", "4"),
                chapter("b3v2", "3", "Capítulo 3v2"),
                chapter("b3", "3"),
                chapter("b1", "1"),
                chapter("more", null, "Extra"),
            )
        val before = keys(previous)
        val own = keys(next)
        val after = keys(ChapterListBusinessService.inheritingKeys(previous, next, emptySet()))
        assertEquals(before["a1"], after["b1"])
        // The latest version of a number stands for it; the others are chapters of their own.
        assertEquals(before["a3"], after["b3v2"])
        assertEquals(own["b3"], after["b3"])
        assertEquals(own["b4"], after["b4"])
        assertEquals(own["more"], after["more"])
        assertEquals(after.size, after.values.toSet().size)
    }

    @Test
    fun `of several versions the migrated work had, the downloaded one gives its key`() {
        val previous = durable(chapter("a1v2", "1", "Capítulo 1v2"), chapter("a1", "1"))
        val next = durable(chapter("b1", "1"))
        val before = keys(previous)
        assertEquals(before["a1v2"], keys(ChapterListBusinessService.inheritingKeys(previous, next, emptySet()))["b1"])
        val downloaded = setOf(checkNotNull(before["a1"]))
        assertEquals(before["a1"], keys(ChapterListBusinessService.inheritingKeys(previous, next, downloaded))["b1"])
    }
}
