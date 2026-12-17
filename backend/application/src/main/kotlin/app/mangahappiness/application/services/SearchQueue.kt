package app.mangahappiness.application.services

import app.mangahappiness.application.SourceFailure
import java.util.concurrent.locks.Condition
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * The fair queue of catalog searches that must reach their source: at most [slots] run at once and
 * the others wait in order of arrival, so searching many sources at the same time never fails for
 * lack of room; every search answers as soon as a slot frees. [slots] stays below the transient
 * catalog's pending limit, leaving room for details loads.
 *
 * A waiting search leaves the queue without running when its request is [cancel]led (the page that
 * asked for it was closed) or its thread is interrupted (the client went away), and then fails with
 * `CANCELLED`. Only [maxWaiting] searches wait at once; one more fails with the retryable
 * `CATALOG_CAPACITY`.
 */
class SearchQueue(
    private val slots: Int = DEFAULT_SLOTS,
    private val maxWaiting: Int = DEFAULT_MAX_WAITING,
) {
    private val lock = ReentrantLock()
    private val queue = ArrayDeque<Waiter>()
    private var taken = 0

    private class Waiter(
        val requestId: String?,
        val signal: Condition,
    ) {
        var granted = false
        var cancelled = false
    }

    init {
        require(slots > 0 && maxWaiting > 0)
    }

    /** Searches waiting for a slot. */
    val waiting: Int get() = lock.withLock { queue.size }

    /** Runs [block] holding a slot, waiting behind the searches that arrived first. */
    fun <T> holding(
        requestId: String?,
        block: () -> T,
    ): T {
        acquire(requestId)
        try {
            return block()
        } finally {
            release()
        }
    }

    /** Takes [requestId] out of the queue; false when it is not waiting (running, finished or unknown). */
    fun cancel(requestId: String): Boolean =
        lock.withLock {
            val waiter = queue.firstOrNull { it.requestId == requestId } ?: return@withLock false
            queue.remove(waiter)
            waiter.cancelled = true
            waiter.signal.signal()
            true
        }

    private fun acquire(requestId: String?) {
        lock.withLock {
            if (Thread.currentThread().isInterrupted) throw SourceFailure("CANCELLED")
            if (queue.isEmpty() && taken < slots) {
                taken++
                return
            }
            if (queue.size >= maxWaiting) throw SourceFailure("CATALOG_CAPACITY", true)
            val waiter = Waiter(requestId, lock.newCondition())
            queue.addLast(waiter)
            try {
                while (!waiter.granted && !waiter.cancelled) waiter.signal.await()
            } catch (_: InterruptedException) {
                if (waiter.granted) {
                    // Granted as it was interrupted: the slot goes to the next search instead.
                    taken--
                    grant()
                } else {
                    queue.remove(waiter)
                }
                Thread.currentThread().interrupt()
                throw SourceFailure("CANCELLED")
            }
            if (!waiter.granted) throw SourceFailure("CANCELLED")
        }
    }

    private fun release() {
        lock.withLock {
            taken--
            grant()
        }
    }

    private fun grant() {
        while (taken < slots && queue.isNotEmpty()) {
            val next = queue.removeFirst()
            next.granted = true
            taken++
            next.signal.signal()
        }
    }

    companion object {
        const val DEFAULT_SLOTS = 8
        const val DEFAULT_MAX_WAITING = 1024
    }
}
