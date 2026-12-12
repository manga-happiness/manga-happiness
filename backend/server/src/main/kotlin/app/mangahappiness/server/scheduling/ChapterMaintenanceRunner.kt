package app.mangahappiness.server.scheduling

import app.mangahappiness.application.services.ChapterMaintenanceService
import org.slf4j.LoggerFactory
import java.util.concurrent.atomic.AtomicBoolean

/**
 * The worker of the chapter maintenance: one low-priority platform thread (`manga-chapter-maintenance`)
 * that runs the active run, of any kind, then waits to be woken by a new run (or for [idleMillis]).
 *
 * [start] first closes a run a stop left cancelling as cancelled; a running one simply resumes with
 * its pending chapters. [close] stops the thread and waits for it: the chapter in
 * progress is interrupted through the operation's cancellation, stays pending and the run stays
 * running, to resume at the next start. A cancellation, including the one a restore requests, ends
 * the run as cancelled.
 */
class ChapterMaintenanceRunner(
    private val maintenance: ChapterMaintenanceService,
    private val idleMillis: Long = IDLE_MILLIS,
) : AutoCloseable {
    private val logger = LoggerFactory.getLogger(ChapterMaintenanceRunner::class.java)
    private val stopping = AtomicBoolean(false)

    @Volatile private var thread: Thread? = null

    fun start() {
        maintenance.settleCancelling()?.let {
            logger.info("Chapter maintenance {} ({}) was being cancelled; it ended cancelled", it.id, it.kind.name)
        }
        thread =
            Thread
                .ofPlatform()
                .name("manga-chapter-maintenance")
                .priority(Thread.MIN_PRIORITY)
                .daemon(true)
                .start(::work)
    }

    override fun close() {
        stopping.set(true)
        maintenance.wake()
        thread?.join(STOP_MILLIS)
    }

    private fun work() {
        while (!stopping.get()) {
            try {
                maintenance.runActive { stopping.get() }
            } catch (failure: Exception) {
                if (!stopping.get()) {
                    logger.warn(
                        "Chapter maintenance worker failed; it tries again later: {}",
                        failure.javaClass.simpleName,
                    )
                }
            }
            if (stopping.get()) return
            maintenance.await(idleMillis)
        }
    }

    private companion object {
        /** How often the idle worker looks for a run it was not woken for. */
        const val IDLE_MILLIS = 60_000L
        const val STOP_MILLIS = 30_000L
    }
}
