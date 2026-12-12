package app.mangahappiness.application.services

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * The fair slots of the real-time conversion, with controlled threads: each step waits for the state
 * it needs (a waiter queued, a slot taken) instead of sleeping.
 */
class ConversionSlotsTest {
    private val threads = mutableListOf<Thread>()

    /** A thread that takes a slot, records [name] and holds it until [release] counts down. */
    private inner class Holder(
        private val slots: ConversionSlots,
        private val name: String,
        private val order: MutableList<String>,
    ) {
        val acquired = CountDownLatch(1)
        val release = CountDownLatch(1)
        val failure = AtomicReference<Throwable?>()
        val thread =
            Thread {
                try {
                    slots.acquire()
                } catch (interrupted: InterruptedException) {
                    failure.set(interrupted)
                    return@Thread
                }
                order += name
                acquired.countDown()
                release.await()
                slots.release()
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
    fun `waiters get their slots in order of arrival`() {
        val slots = ConversionSlots(1)
        val order = Collections.synchronizedList(mutableListOf<String>())
        slots.acquire()
        val holders =
            listOf("first", "second", "third").mapIndexed { index, name ->
                Holder(slots, name, order).also { until("$name queues") { slots.waiting == index + 1 } }
            }
        slots.release()
        holders.forEach { holder ->
            assertTrue(holder.acquired.reached())
            // Only one slot: the next waiter is still queued while this one holds it.
            assertEquals(1, slots.held)
            holder.release.countDown()
        }
        join()
        assertEquals(listOf("first", "second", "third"), order)
        assertEquals(0, slots.held)
        assertEquals(0, slots.waiting)
    }

    @Test
    fun `a new request never passes one that waits`() {
        val slots = ConversionSlots(2)
        val order = Collections.synchronizedList(mutableListOf<String>())
        slots.acquire()
        slots.acquire()
        val waiter = Holder(slots, "waiter", order)
        until("the waiter queues") { slots.waiting == 1 }
        // A slot comes back and goes to the waiter, never to the request that arrives afterwards.
        slots.release()
        assertTrue(waiter.acquired.reached())
        val late = Holder(slots, "late", order)
        until("the late request queues") { slots.waiting == 1 }
        assertEquals(listOf("waiter"), order)
        waiter.release.countDown()
        assertTrue(late.acquired.reached())
        late.release.countDown()
        join()
        slots.release()
        assertEquals(listOf("waiter", "late"), order)
    }

    @Test
    fun `raising the limit hands slots to the waiters at once`() {
        val slots = ConversionSlots(1)
        val order = Collections.synchronizedList(mutableListOf<String>())
        slots.acquire()
        val first = Holder(slots, "first", order)
        until("the first waiter queues") { slots.waiting == 1 }
        val second = Holder(slots, "second", order)
        until("the second waiter queues") { slots.waiting == 2 }
        slots.resize(3)
        assertTrue(first.acquired.reached())
        assertTrue(second.acquired.reached())
        assertEquals(3, slots.held)
        assertEquals(0, slots.waiting)
        first.release.countDown()
        second.release.countDown()
        join()
        slots.release()
        assertEquals(0, slots.held)
    }

    @Test
    fun `lowering the limit applies only as slots come back`() {
        val slots = ConversionSlots(3)
        val order = Collections.synchronizedList(mutableListOf<String>())
        repeat(3) { slots.acquire() }
        slots.resize(1)
        // Nothing held is taken away.
        assertEquals(3, slots.held)
        val waiter = Holder(slots, "waiter", order)
        until("the waiter queues") { slots.waiting == 1 }
        slots.release()
        assertEquals(2, slots.held)
        assertEquals(1, slots.waiting)
        slots.release()
        assertEquals(1, slots.held)
        assertEquals(1, slots.waiting)
        assertFalse(waiter.acquired.await(0, TimeUnit.MILLISECONDS))
        // The last of the old slots comes back: the limit of 1 now has room.
        slots.release()
        assertTrue(waiter.acquired.reached())
        assertEquals(1, slots.held)
        waiter.release.countDown()
        join()
        assertEquals(0, slots.held)
    }

    @Test
    fun `an interrupted waiter leaves the queue without taking a slot`() {
        val slots = ConversionSlots(1)
        val order = Collections.synchronizedList(mutableListOf<String>())
        slots.acquire()
        val interrupted = Holder(slots, "interrupted", order)
        until("the first waiter queues") { slots.waiting == 1 }
        val next = Holder(slots, "next", order)
        until("the second waiter queues") { slots.waiting == 2 }
        interrupted.thread.interrupt()
        interrupted.thread.join(TimeUnit.SECONDS.toMillis(10))
        assertTrue(interrupted.failure.get() is InterruptedException)
        assertEquals(1, slots.waiting)
        assertEquals(1, slots.held)
        slots.release()
        assertTrue(next.acquired.reached())
        assertEquals(1, slots.held)
        next.release.countDown()
        join()
        assertEquals(listOf("next"), order)
        assertEquals(0, slots.held)
    }

    @Test
    fun `an interrupted thread takes no slot even when one is free`() {
        val slots = ConversionSlots(1)
        Thread.currentThread().interrupt()
        try {
            assertThrows<InterruptedException> { slots.acquire() }
        } finally {
            Thread.interrupted()
        }
        assertEquals(0, slots.held)
        slots.holding { assertEquals(1, slots.held) }
        assertEquals(0, slots.held)
    }

    @Test
    fun `a limit below 1 is refused`() {
        assertThrows<IllegalArgumentException> { ConversionSlots(0) }
        val slots = ConversionSlots(2)
        assertThrows<IllegalArgumentException> { slots.resize(0) }
        assertEquals(2, slots.limit)
        assertThrows<IllegalStateException> { slots.release() }
    }
}
