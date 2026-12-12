package app.mangahappiness.server.scheduling

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.slf4j.LoggerFactory
import kotlin.coroutines.cancellation.CancellationException

/**
 * Periodic tasks with a fixed delay between the end of one run and the start of the next, each in
 * its own loop on [dispatcher]. A failing run is logged and the loop goes on. [close] cancels the
 * loops and waits for a run in progress to finish, so nothing runs once it returns.
 */
class FixedDelayLoops(
    private val dispatcher: CoroutineDispatcher,
) : AutoCloseable {
    private val logger = LoggerFactory.getLogger(FixedDelayLoops::class.java)
    private val scope = CoroutineScope(SupervisorJob() + dispatcher)
    private val jobs = mutableListOf<Job>()

    /** Runs [task] now and then [delayMillis] after each run ends. */
    fun every(
        name: String,
        delayMillis: Long,
        task: () -> Unit,
    ) {
        require(delayMillis > 0) { "The delay of $name must be positive" }
        jobs +=
            scope.launch {
                while (isActive) {
                    try {
                        task()
                    } catch (failure: CancellationException) {
                        throw failure
                    } catch (failure: Exception) {
                        logger.error("Scheduled task {} failed: {}", name, failure.toString())
                    }
                    delay(delayMillis)
                }
            }
    }

    /** True while some loop has not ended. */
    fun active(): Boolean = jobs.any { it.isActive }

    override fun close() {
        runBlocking { jobs.forEach { it.cancelAndJoin() } }
    }
}
