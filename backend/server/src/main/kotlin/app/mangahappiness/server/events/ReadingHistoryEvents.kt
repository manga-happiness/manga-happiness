package app.mangahappiness.server.events

import java.util.concurrent.ConcurrentHashMap

/** SSE revisions for the signed-in account's history. */
class ReadingHistoryEvents {
    private val revisions = ConcurrentHashMap<String, Long>()

    fun revision(userId: String): Long = revisions[userId] ?: 0L

    fun changed(userId: String) {
        revisions.merge(userId, 1L, Long::plus)
    }
}
