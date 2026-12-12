package app.mangahappiness.infrastructure.storage.exposed.adapters

import app.mangahappiness.application.AccountFailure
import app.mangahappiness.application.models.HistoryRecord
import app.mangahappiness.application.models.ReadingHistoryPage
import app.mangahappiness.application.stores.ReadingHistoryStore
import app.mangahappiness.domain.models.progress.ChapterIdentity
import app.mangahappiness.domain.services.ReadingProgressBusinessService
import app.mangahappiness.infrastructure.security.SecretCipher
import app.mangahappiness.infrastructure.security.SecretDecryptionException
import app.mangahappiness.infrastructure.storage.exposed.BusinessDatabase
import app.mangahappiness.infrastructure.storage.exposed.tables.ReadingHistoryTable
import app.mangahappiness.infrastructure.storage.exposed.tables.UserLibraryEntriesTable
import app.mangahappiness.infrastructure.storage.exposed.tables.UsersTable
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.SortOrder
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.less
import org.jetbrains.exposed.v1.core.or
import org.jetbrains.exposed.v1.jdbc.andWhere
import org.jetbrains.exposed.v1.jdbc.deleteWhere
import org.jetbrains.exposed.v1.jdbc.select
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.upsert
import java.security.SecureRandom

internal class ReadingHistoryPersistenceAdapter(
    private val db: BusinessDatabase,
) : ReadingHistoryStore {
    private val cursors = SecretCipher(ByteArray(32).also(SecureRandom()::nextBytes))

    override fun page(
        userId: String,
        cursor: String?,
        limit: Int,
    ): ReadingHistoryPage {
        require(limit in 1..100) { "Invalid reading history limit" }
        val boundary = cursor?.let { decode(it, userId) }
        val table = ReadingHistoryTable
        val rows =
            db.read {
                val user = user(userId)
                val query = table.selectAll().where { table.userId eq user }
                boundary?.let { (time, id) ->
                    query.andWhere { (table.readAt less time) or ((table.readAt eq time) and (table.id less id)) }
                }
                query.orderBy(table.readAt to SortOrder.DESC, table.id to SortOrder.DESC).limit(limit + 1).toList()
            }
        val entries = rows.take(limit)
        val next =
            entries.lastOrNull()?.takeIf { rows.size > limit }?.let {
                cursors.encrypt("${it[table.readAt]}:${it[table.id]}", context(userId))
            }
        return ReadingHistoryPage(entries.map(::record), next)
    }

    override fun entry(
        userId: String,
        libraryId: String,
    ): HistoryRecord? =
        db.read {
            entryRow(user(userId), libraryId)?.let(::record)
        }

    override fun remove(
        userId: String,
        libraryId: String,
    ): Boolean =
        db.write {
            val user = user(userId)
            ReadingHistoryTable.deleteWhere {
                (ReadingHistoryTable.userId eq user) and (ReadingHistoryTable.libraryId eq libraryId)
            } > 0
        }

    override fun clear(userId: String): Boolean =
        db.write {
            val user = user(userId)
            ReadingHistoryTable.deleteWhere { ReadingHistoryTable.userId eq user } > 0
        }

    override fun merge(
        userId: String,
        record: HistoryRecord,
    ): Boolean =
        db.write {
            val user = user(userId)
            val readAt = entryRow(user, record.libraryId)?.get(ReadingHistoryTable.readAt)
            ReadingProgressBusinessService.newer(readAt, record.readAt) && recordReading(user, record)
        }

    private fun decode(
        cursor: String,
        userId: String,
    ): Pair<Long, Int> {
        require(cursor.length <= 128) { "Invalid reading history cursor" }
        val text =
            try {
                cursors.decrypt(cursor, context(userId))
            } catch (_: SecretDecryptionException) {
                throw IllegalArgumentException("Invalid reading history cursor")
            }
        return text.substringBefore(':').toLong() to text.substringAfter(':').toInt()
    }

    private fun context(userId: String) = "reading-history-cursor:$userId"

    private fun entryRow(
        user: Int,
        libraryId: String,
    ): ResultRow? =
        ReadingHistoryTable
            .selectAll()
            .where { (ReadingHistoryTable.userId eq user) and (ReadingHistoryTable.libraryId eq libraryId) }
            .singleOrNull()

    private fun record(row: ResultRow): HistoryRecord =
        with(ReadingHistoryTable) {
            HistoryRecord(
                row[libraryId],
                ChapterIdentity(row[sourceId], row[mangaId], row[chapterId]),
                row[chapterName],
                row[chapterNumber],
                row[readAt],
            )
        }

    private fun user(publicId: String): Int =
        UsersTable
            .selectAll()
            .where { UsersTable.publicId eq publicId }
            .singleOrNull()
            ?.get(UsersTable.id) ?: throw AccountFailure(AccountFailure.USER_NOT_FOUND)

    companion object {
        /** Called in the writer transaction that accepted the reading or imported it. */
        fun recordReading(
            user: Int,
            record: HistoryRecord,
        ): Boolean {
            val personal = UserLibraryEntriesTable
            val member =
                personal
                    .select(personal.id)
                    .where { (personal.userId eq user) and (personal.libraryId eq record.libraryId) }
                    .any()
            if (!member) return false
            ReadingHistoryTable.upsert(ReadingHistoryTable.userId, ReadingHistoryTable.libraryId) {
                it[userId] = user
                it[libraryId] = record.libraryId
                it[sourceId] = record.chapter.sourceId
                it[mangaId] = record.chapter.mangaId
                it[chapterId] = record.chapter.chapterId
                it[chapterName] = record.chapterName
                it[chapterNumber] = record.chapterNumber
                it[readAt] = record.readAt
            }
            return true
        }
    }
}
