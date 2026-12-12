package app.mangahappiness.infrastructure.runtime.process

import org.slf4j.LoggerFactory
import java.time.Duration
import java.util.concurrent.atomic.AtomicLong

/**
 * The production launcher exits with [EXIT_CODE] (`EX_CONFIG`) when the container forbids the
 * identity switch (`no-new-privileges`). A runner, solver or verification process ending with it
 * before its handshake fails with the typed [CODE] instead of a generic unavailability, and the
 * explanation is logged at most once per [LOG_INTERVAL].
 */
object RunnerIsolation {
    const val CODE = "RUNNER_ISOLATION_UNAVAILABLE"
    const val EXIT_CODE = 78
    private val LOG_INTERVAL: Duration = Duration.ofMinutes(10)
    private val logger = LoggerFactory.getLogger(RunnerIsolation::class.java)
    private val lastLog = AtomicLong(Long.MIN_VALUE)

    /** Whether [process] ended (waiting up to [wait]) with the launcher's isolation exit code; logs it when so. */
    fun refused(
        process: RunnerProcess,
        wait: Duration = Duration.ofMillis(500),
    ): Boolean {
        if (process.exitCode() == null) runCatching { process.waitFor(wait) }
        if (process.exitCode() != EXIT_CODE) return false
        val now = System.nanoTime()
        val last = lastLog.get()
        if ((last == Long.MIN_VALUE || now - last >= LOG_INTERVAL.toNanos()) && lastLog.compareAndSet(last, now)) {
            logger.error(
                "runner isolation unavailable: the container sets no-new-privileges; the runner launcher cannot switch to its user",
            )
        }
        return true
    }
}
