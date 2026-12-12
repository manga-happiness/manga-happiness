package app.mangahappiness.application.services

import app.mangahappiness.domain.services.RealTimeConversionBusinessService
import java.util.concurrent.locks.Condition
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * The fair semaphore of the real-time image conversions: at most [limit] slots are held at once and
 * requests without one wait in order of arrival (a new request never passes one that waits).
 *
 * - [resize] applies without a restart: a larger limit hands slots to the waiters at once, a smaller
 *   one only holds back the slots as they are [release]d (nothing held is taken away).
 * - [acquire] waits interruptibly: an interrupted request leaves the queue without a slot, and a slot
 *   granted to it just as it was interrupted goes to the next one in the queue.
 */
class ConversionSlots(
    limit: Int = RealTimeConversionBusinessService.DEFAULT_SLOTS,
) {
    private val lock = ReentrantLock()
    private val queue = ArrayDeque<Waiter>()
    private var allowed = checked(limit)
    private var taken = 0

    private class Waiter(
        val signal: Condition,
    ) {
        var granted = false
    }

    /** The limit in force. */
    val limit: Int get() = lock.withLock { allowed }

    /** Slots held now, which may exceed [limit] right after it was lowered. */
    val held: Int get() = lock.withLock { taken }

    /** Requests waiting for a slot. */
    val waiting: Int get() = lock.withLock { queue.size }

    /** Changes the limit to [value] (at least 1); waiters that now fit get their slots, in order. */
    fun resize(value: Int) {
        lock.withLock {
            allowed = checked(value)
            grant()
        }
    }

    /**
     * Takes a slot, waiting behind the requests that arrived first; throws [InterruptedException],
     * without a slot, when the thread is interrupted before or while it waits.
     */
    @Throws(InterruptedException::class)
    fun acquire() {
        lock.lockInterruptibly()
        try {
            if (queue.isEmpty() && taken < allowed) {
                taken++
                return
            }
            val waiter = Waiter(lock.newCondition())
            queue.addLast(waiter)
            try {
                while (!waiter.granted) waiter.signal.await()
            } catch (interrupted: InterruptedException) {
                if (waiter.granted) {
                    // Granted as it was interrupted: the slot goes to the next request instead.
                    taken--
                    grant()
                } else {
                    queue.remove(waiter)
                }
                throw interrupted
            }
        } finally {
            lock.unlock()
        }
    }

    /** Returns a slot taken by [acquire]; the first waiter gets it while the limit allows. */
    fun release() {
        lock.withLock {
            check(taken > 0) { "No conversion slot is held" }
            taken--
            grant()
        }
    }

    /** Runs [block] holding a slot, released when it ends however it ends. */
    @Throws(InterruptedException::class)
    fun <T> holding(block: () -> T): T {
        acquire()
        try {
            return block()
        } finally {
            release()
        }
    }

    private fun grant() {
        while (taken < allowed && queue.isNotEmpty()) {
            val next = queue.removeFirst()
            next.granted = true
            taken++
            next.signal.signal()
        }
    }

    private fun checked(value: Int): Int {
        require(value >= RealTimeConversionBusinessService.MIN_SLOTS) { "A conversion slot limit is at least 1" }
        return value
    }
}
