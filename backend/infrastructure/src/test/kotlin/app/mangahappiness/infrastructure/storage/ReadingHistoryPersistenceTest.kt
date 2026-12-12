package app.mangahappiness.infrastructure.storage

import app.mangahappiness.application.models.HistoryRecord
import app.mangahappiness.application.stores.ReadingHistoryStore
import app.mangahappiness.application.stores.ReadingProgressStore
import app.mangahappiness.domain.models.progress.ChapterIdentity
import app.mangahappiness.domain.models.progress.ProgressChange
import app.mangahappiness.domain.models.progress.ReadingPosition
import app.mangahappiness.infrastructure.storage.exposed.BusinessPersistence
import app.mangahappiness.infrastructure.storage.exposed.tables.ReadingHistoryTable
import app.mangahappiness.infrastructure.storage.exposed.tables.ServerLibraryEntriesTable
import app.mangahappiness.infrastructure.storage.exposed.tables.UserLibraryEntriesTable
import app.mangahappiness.infrastructure.storage.exposed.tables.UsersTable
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.deleteWhere
import org.jetbrains.exposed.v1.jdbc.insert
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path

@WithPersistence
class ReadingHistoryPersistenceTest {
    @TempDir
    lateinit var directory: Path

    @Test
    fun `history cursors page timestamps with ties and are bound to the account`() {
        val fixture = fixture()
        val store = fixture.bean<ReadingHistoryStore>()
        seed(fixture, "outside", 200)
        seed(fixture, "unread", 100)
        val first = store.page(ANA, null, 1)
        assertEquals(listOf("outside"), first.entries.map { it.libraryId })
        val cursor = checkNotNull(first.nextCursor)
        val second = store.page(ANA, cursor, 1)
        assertEquals(listOf("personal"), second.entries.map { it.libraryId })
        val third = store.page(ANA, second.nextCursor, 1)
        assertEquals(listOf("unread"), third.entries.map { it.libraryId })
        assertNull(third.nextCursor)
        assertThrows<IllegalArgumentException> { store.page(BIA, cursor, 1) }
        val altered = cursor.replaceRange(4, 5, if (cursor[4] == 'A') "B" else "A")
        assertThrows<IllegalArgumentException> { store.page(ANA, altered, 1) }
        assertEquals(
            "other-account",
            store
                .page(BIA, null, 10)
                .entries
                .single()
                .chapter.chapterId,
        )
        assertFalse(store.remove(BIA, "outside"))
        assertTrue(store.clear(BIA))
        assertEquals(3, store.page(ANA, null, 10).entries.size)
    }

    @Test
    fun `history outlives personal membership and cascades from account and server work`() {
        val fixture = fixture()
        val store = fixture.bean<ReadingHistoryStore>()
        seed(fixture, "outside", 200)
        fixture.write {
            UserLibraryEntriesTable.deleteWhere { UserLibraryEntriesTable.userId eq 1 }
        }
        assertEquals("latest", store.entry(ANA, "personal")?.chapter?.chapterId)
        fixture.write {
            UsersTable.deleteWhere { UsersTable.publicId eq BIA }
            ServerLibraryEntriesTable.deleteWhere { ServerLibraryEntriesTable.libraryId eq "personal" }
        }
        assertEquals(listOf("outside"), store.page(ANA, null, 10).entries.map { it.libraryId })
        assertTrue(store.remove(ANA, "outside"))
        assertNull(store.entry(ANA, "outside"))
    }

    @Test
    fun `history follows accepted reading writes in the personal library`() {
        val fixture = fixture()
        val progress = fixture.bean<ReadingProgressStore>()
        val history = fixture.bean<ReadingHistoryStore>()
        val chapter = ChapterIdentity("source", "m-personal", "chapter-10")
        val position = ProgressChange.Position(ReadingPosition(2, 1, 2))
        val record = HistoryRecord("personal", chapter, "Chapter 10", "10", 250)
        assertTrue(progress.save(ANA, chapter, position, 1, record).conflict)
        assertEquals("latest", history.entry(ANA, "personal")?.chapter?.chapterId)
        val firstPage = ProgressChange.Position(ReadingPosition(0, 1, 0))
        assertFalse(progress.save(ANA, chapter, firstPage, 0, record).historyChanged)
        assertTrue(progress.save(ANA, chapter, position, 0, record).historyChanged)
        assertEquals(record, history.entry(ANA, "personal"))

        val outside = ChapterIdentity("source", "m-outside", "chapter-10")
        val outcome = progress.save(ANA, outside, position, 0, record.copy(libraryId = "outside", chapter = outside))
        assertTrue(outcome.changed)
        assertFalse(outcome.historyChanged)
        assertNull(history.entry(ANA, "outside"))
    }

    private fun fixture() =
        PersistenceFixture(
            directory.resolve("business.sqlite"),
            listOf(BusinessPersistence.MIGRATIONS, "classpath:db/reading-history"),
        )

    private fun seed(
        fixture: PersistenceFixture,
        libraryId: String,
        time: Long,
    ) {
        fixture.write {
            ReadingHistoryTable.insert {
                it[userId] = 1
                it[ReadingHistoryTable.libraryId] = libraryId
                it[sourceId] = "source"
                it[mangaId] = "m-$libraryId"
                it[chapterId] = "chapter"
                it[readAt] = time
            }
        }
    }

    private companion object {
        const val ANA = "00000000-0000-0000-0000-000000000001"
        const val BIA = "00000000-0000-0000-0000-000000000002"
    }
}
