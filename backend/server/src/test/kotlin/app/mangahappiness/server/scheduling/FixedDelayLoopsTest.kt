package app.mangahappiness.server.scheduling

import kotlinx.coroutines.asCoroutineDispatcher
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

@Timeout(30)
class FixedDelayLoopsTest {
    private val executor = Executors.newVirtualThreadPerTaskExecutor()
    private val dispatcher = executor.asCoroutineDispatcher()

    @Test
    fun `a failing run does not end its loop`() {
        val runs = AtomicInteger()
        val recovered = CountDownLatch(3)
        FixedDelayLoops(dispatcher).use { loops ->
            loops.every("flaky", 10) {
                if (runs.incrementAndGet() % 2 == 1) error("simulated failure")
                recovered.countDown()
            }
            assertTrue(recovered.await(10, TimeUnit.SECONDS), "runs after failures must go on")
            assertTrue(loops.active())
        }
    }

    @Test
    fun `closing waits for the run in progress and leaves nothing running`() {
        val started = CountDownLatch(1)
        val running = AtomicBoolean()
        val finished = AtomicInteger()
        val loops = FixedDelayLoops(dispatcher)
        loops.every("slow", 10) {
            running.set(true)
            started.countDown()
            Thread.sleep(300)
            finished.incrementAndGet()
            running.set(false)
        }
        loops.every("quick", 5) {}
        assertTrue(started.await(10, TimeUnit.SECONDS))
        loops.close()
        assertFalse(loops.active())
        assertFalse(running.get(), "close returned while a run was in progress")
        val count = finished.get()
        Thread.sleep(100)
        assertEquals(count, finished.get(), "no run starts after close")
    }
}
