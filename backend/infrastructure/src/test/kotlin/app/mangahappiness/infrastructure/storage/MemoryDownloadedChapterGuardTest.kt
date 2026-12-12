package app.mangahappiness.infrastructure.storage

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class MemoryDownloadedChapterGuardTest {
    private val guard = MemoryDownloadedChapterGuard()

    /** Waits until [condition] holds, failing after five seconds. */
    private fun eventually(condition: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        while (!condition()) {
            check(System.nanoTime() < deadline) { "condition not reached" }
            Thread.sleep(5)
        }
    }

    @Test
    fun `the same chapter is serialized and the waiting holder runs after the release`() {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val order = Collections.synchronizedList(mutableListOf<String>())
        val holder =
            Thread {
                guard.locked("a") {
                    entered.countDown()
                    release.await()
                    order += "first"
                }
            }.also { it.start() }
        assertTrue(entered.await(5, TimeUnit.SECONDS))
        val waiter = Thread { guard.locked("a") { order += "second" } }.also { it.start() }
        eventually { guard.waiting("a") == 1 }
        assertTrue(order.isEmpty())
        release.countDown()
        holder.join(5_000)
        waiter.join(5_000)
        assertEquals(listOf("first", "second"), order)
        assertEquals(0, guard.tracked())
    }

    @Test
    fun `other chapters are not blocked, holds are reentrant and nothing is left behind`() {
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val holder =
            Thread {
                guard.locked("a") {
                    entered.countDown()
                    release.await()
                }
            }.also { it.start() }
        assertTrue(entered.await(5, TimeUnit.SECONDS))
        assertEquals("b", guard.locked("b") { guard.locked(listOf("b", "c")) { "b" } })
        release.countDown()
        holder.join(5_000)
        assertThrows(IllegalStateException::class.java) { guard.locked("a") { guard.locked("a") { error("failed inside") } } }
        assertEquals(0, guard.tracked())
        assertEquals("again", guard.locked("a") { "again" })
    }

    @Test
    fun `several chapters taken in opposite orders never deadlock`() {
        val pool = Executors.newFixedThreadPool(4)
        try {
            val tasks =
                (1..400).map { round ->
                    pool.submit {
                        val ids = if (round % 2 == 0) listOf("x", "y", "z") else listOf("z", "y", "x")
                        guard.locked(ids) { guard.locked(ids.first()) { Thread.yield() } }
                    }
                }
            tasks.forEach { it.get(10, TimeUnit.SECONDS) }
        } finally {
            pool.shutdownNow()
        }
        assertEquals(0, guard.tracked())
        assertFalse(guard.waiting("x") > 0)
    }
}
