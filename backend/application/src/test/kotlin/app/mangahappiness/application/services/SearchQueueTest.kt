package app.mangahappiness.application.services

import app.mangahappiness.application.SourceFailure
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/** The fair queue of catalog searches, with controlled threads that wait for the state they need. */
class SearchQueueTest {
    private val threads = mutableListOf<Thread>()

    /** A search that records [name] once it runs and holds its slot until [release] counts down. */
    private inner class Search(
        private val queue: SearchQueue,
        private val name: String,
        private val order: MutableList<String>,
    ) {
        val running = CountDownLatch(1)
        val release = CountDownLatch(1)
        val failure = AtomicReference<String?>()
        val thread =
            Thread {
                try {
                    queue.holding(name) {
                        order += name
                        running.countDown()
                        release.await()
                    }
                } catch (failed: SourceFailure) {
                    failure.set(failed.code)
                }
            }.also {
                it.isDaemon = true
                threads += it
                it.start()
            }
    }

    private fun until(
        what: String,
        condition: () -> Boolean,
    ) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        while (!condition()) {
            check(System.nanoTime() < deadline) { "Timed out waiting until $what" }
            Thread.onSpinWait()
        }
    }

    private fun CountDownLatch.reached(): Boolean = await(10, TimeUnit.SECONDS)

    private fun join() = threads.forEach { it.join(TimeUnit.SECONDS.toMillis(10)) }

    @Test
    fun `searches beyond the slots wait and run in order of arrival instead of failing`() {
        val queue = SearchQueue(slots = 2)
        val order = Collections.synchronizedList(mutableListOf<String>())
        val first = Search(queue, "first", order)
        assertTrue(first.running.reached())
        val second = Search(queue, "second", order)
        assertTrue(second.running.reached())
        val waiting =
            listOf("third", "fourth", "fifth").mapIndexed { index, name ->
                Search(queue, name, order).also { until("$name queues") { queue.waiting == index + 1 } }
            }
        first.release.countDown()
        second.release.countDown()
        waiting.forEach { search ->
            assertTrue(search.running.reached())
            search.release.countDown()
        }
        join()
        assertEquals(listOf("first", "second", "third", "fourth", "fifth"), order)
        assertTrue((listOf(first, second) + waiting).all { it.failure.get() == null })
    }

    @Test
    fun `a cancelled or interrupted waiting search leaves the queue without running`() {
        val queue = SearchQueue(slots = 1)
        val order = Collections.synchronizedList(mutableListOf<String>())
        val holder = Search(queue, "holder", order)
        assertTrue(holder.running.reached())
        val cancelled = Search(queue, "cancelled", order)
        until("cancelled queues") { queue.waiting == 1 }
        val interrupted = Search(queue, "interrupted", order)
        until("interrupted queues") { queue.waiting == 2 }
        val next = Search(queue, "next", order)
        until("next queues") { queue.waiting == 3 }
        assertTrue(queue.cancel("cancelled"))
        assertFalse(queue.cancel("holder"), "a running search is cancelled in the runner, not in the queue")
        interrupted.thread.interrupt()
        until("both leave") { queue.waiting == 1 }
        holder.release.countDown()
        assertTrue(next.running.reached())
        next.release.countDown()
        join()
        assertEquals(listOf("holder", "next"), order)
        assertEquals("CANCELLED", cancelled.failure.get())
        assertEquals("CANCELLED", interrupted.failure.get())
    }

    @Test
    fun `the waiting room is bounded`() {
        val queue = SearchQueue(slots = 1, maxWaiting = 1)
        val order = Collections.synchronizedList(mutableListOf<String>())
        val holder = Search(queue, "holder", order)
        assertTrue(holder.running.reached())
        val waiting = Search(queue, "waiting", order)
        until("waiting queues") { queue.waiting == 1 }
        assertEquals("CATALOG_CAPACITY", assertThrows<SourceFailure> { queue.holding("full") {} }.code)
        holder.release.countDown()
        assertTrue(waiting.running.reached())
        waiting.release.countDown()
        join()
    }
}
