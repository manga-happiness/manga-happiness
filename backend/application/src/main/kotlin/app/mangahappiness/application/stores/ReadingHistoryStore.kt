package app.mangahappiness.application.stores

import app.mangahappiness.application.models.HistoryRecord
import app.mangahappiness.application.models.ReadingHistoryPage

interface ReadingHistoryStore {
    fun page(
        userId: String,
        cursor: String?,
        limit: Int,
    ): ReadingHistoryPage

    fun entry(
        userId: String,
        libraryId: String,
    ): HistoryRecord?

    fun remove(
        userId: String,
        libraryId: String,
    ): Boolean

    fun clear(userId: String): Boolean

    /** Imports a reading only if it is newer than the account's current record for that work. */
    fun merge(
        userId: String,
        record: HistoryRecord,
    ): Boolean
}
