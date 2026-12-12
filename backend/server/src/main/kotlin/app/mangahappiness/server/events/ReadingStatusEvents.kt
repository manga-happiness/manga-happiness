package app.mangahappiness.server.events

import java.util.concurrent.ConcurrentHashMap

/** Invalidation revisions are scoped to the account whose reading state changed. */
class ReadingStatusEvents {
    private val revisions = ConcurrentHashMap<String, Long>()

    fun revision(userId: String): Long = revisions[userId] ?: 0L

    fun changed(userId: String) {
        revisions.merge(userId, 1L, Long::plus)
    }
}
