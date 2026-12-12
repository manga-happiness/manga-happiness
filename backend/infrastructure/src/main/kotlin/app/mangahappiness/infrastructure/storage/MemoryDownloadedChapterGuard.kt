package app.mangahappiness.infrastructure.storage

import app.mangahappiness.application.ports.DownloadedChapterGuard
import java.util.concurrent.locks.ReentrantLock

/**
 * The in-memory [DownloadedChapterGuard] of the single application instance: one reentrant lock per
 * downloaded chapter id, created on first use and forgotten when no thread holds or waits for it.
 * Several ids are always taken in sorted order and released in reverse order.
 */
class MemoryDownloadedChapterGuard : DownloadedChapterGuard {
    private class Holder {
        val lock = ReentrantLock()

        /** Threads holding or waiting for [lock], counting each reentrant hold; guarded by [holders]. */
        var users = 0
    }

    private val holders = HashMap<String, Holder>()

    override fun <T> locked(
        ids: Collection<String>,
        action: () -> T,
    ): T {
        val acquired = ArrayList<Pair<String, Holder>>()
        try {
            for (id in ids.distinct().sorted()) {
                val holder = synchronized(holders) { holders.getOrPut(id, ::Holder).also { it.users++ } }
                try {
                    holder.lock.lock()
                } catch (failure: Throwable) {
                    release(id, holder, locked = false)
                    throw failure
                }
                acquired += id to holder
            }
            return action()
        } finally {
            for ((id, holder) in acquired.asReversed()) release(id, holder, locked = true)
        }
    }

    /** How many threads wait for the guard of [id] (tests observe a deletion queued behind a swap). */
    internal fun waiting(id: String): Int = synchronized(holders) { holders[id]?.lock?.queueLength ?: 0 }

    /** How many ids are currently held or awaited (tests check that nothing leaks). */
    internal fun tracked(): Int = synchronized(holders) { holders.size }

    private fun release(
        id: String,
        holder: Holder,
        locked: Boolean,
    ) {
        if (locked) holder.lock.unlock()
        synchronized(holders) {
            holder.users--
            if (holder.users == 0) holders.remove(id)
        }
    }
}
