package app.mangahappiness.infrastructure.runtime.channel

import java.time.Duration
import java.util.concurrent.ConcurrentHashMap

/**
 * Rate limit for contract diagnostics of a channel: an identical diagnostic is written once, then
 * only as a periodic reminder carrying how many times it repeated. Diagnostics have a fixed format
 * (direction, role, message type, pointer/keyword pairs) and never include payload values.
 */
internal class ProcessViolationLog(
    private val warn: (String) -> Unit,
    private val reminder: Duration = Duration.ofMinutes(10),
    private val now: () -> Long = System::nanoTime,
) {
    private class Seen(
        val loggedAt: Long,
        val suppressed: Long,
    )

    private val seen = ConcurrentHashMap<String, Seen>()

    fun violation(diagnostic: String) {
        // Undeclared incoming types can vary without bound; forgetting them only repeats a report.
        if (seen.size >= MAX_DIAGNOSTICS) seen.clear()
        var message: String? = null
        seen.compute(diagnostic) { _, previous ->
            val time = now()
            when {
                previous == null -> {
                    message = diagnostic
                    Seen(time, 0)
                }

                time - previous.loggedAt >= reminder.toNanos() -> {
                    message = "$diagnostic repeated=${previous.suppressed + 1} since last report"
                    Seen(time, 0)
                }

                else -> {
                    Seen(previous.loggedAt, previous.suppressed + 1)
                }
            }
        }
        message?.let(warn)
    }

    private companion object {
        const val MAX_DIAGNOSTICS = 1024
    }
}
