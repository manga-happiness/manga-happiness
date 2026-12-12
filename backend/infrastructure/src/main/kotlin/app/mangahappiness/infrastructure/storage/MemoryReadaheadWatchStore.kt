package app.mangahappiness.infrastructure.storage

import app.mangahappiness.application.models.ReadaheadWatch
import app.mangahappiness.application.stores.ReadaheadWatchStore
import app.mangahappiness.domain.models.progress.ChapterIdentity

class MemoryReadaheadWatchStore(
    private val now: () -> Long = System::currentTimeMillis,
    private val capacity: Int = 4096,
) : ReadaheadWatchStore {
    private data class Entry(
        val watch: ReadaheadWatch,
        val expiresAt: Long,
    )

    private val lock = Any()
    private val entries =
        object : LinkedHashMap<Pair<String, ChapterIdentity>, Entry>(16, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Pair<String, ChapterIdentity>, Entry>?): Boolean =
                size > capacity
        }

    override fun open(
        userId: String,
        chapter: ChapterIdentity,
        watch: ReadaheadWatch,
        ttlMillis: Long,
    ) {
        synchronized(lock) {
            val time = now()
            entries.values.removeIf { it.expiresAt <= time }
            entries[userId to chapter] = Entry(watch.copy(fired = false), time + ttlMillis)
        }
    }

    override fun watch(
        userId: String,
        chapter: ChapterIdentity,
    ): ReadaheadWatch? = synchronized(lock) { liveEntry(userId to chapter)?.watch }

    override fun claim(
        userId: String,
        chapter: ChapterIdentity,
        watch: ReadaheadWatch,
    ): Boolean =
        synchronized(lock) {
            val key = userId to chapter
            val entry = liveEntry(key) ?: return@synchronized false
            if (entry.watch !== watch || watch.fired) return@synchronized false
            entries[key] = entry.copy(watch = watch.copy(fired = true))
            true
        }

    private fun liveEntry(key: Pair<String, ChapterIdentity>): Entry? {
        val entry = entries[key] ?: return null
        if (entry.expiresAt > now()) return entry
        entries.remove(key)
        return null
    }
}
