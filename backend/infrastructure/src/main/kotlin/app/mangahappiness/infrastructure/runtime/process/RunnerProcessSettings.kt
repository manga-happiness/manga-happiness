package app.mangahappiness.infrastructure.runtime.process

import java.time.Duration

/**
 * Tunables of the runner process, read by the supervisor on every check so a change applies
 * without a restart (the worker count is sent to the running runner).
 *
 * - [idlePeriod]: time without leases, operations or open interventions before an orderly stop;
 *   zero disables the idle stop.
 * - [recycleRssBytes]: resident memory above which an idle runner is restarted; null disables it.
 * - [workers]: worker threads requested; the runner uses at most the processors available.
 * - [heartbeat]: period the runner beats at; [missedHeartbeats] periods without one while
 *   operations exist kill the process.
 */
data class RunnerProcessSettings(
    val idlePeriod: Duration = DEFAULT_IDLE_PERIOD,
    val recycleRssBytes: Long? = null,
    val workers: Int = DEFAULT_WORKERS,
    val heartbeat: Duration = DEFAULT_HEARTBEAT,
    val missedHeartbeats: Int = DEFAULT_MISSED_HEARTBEATS,
    val handshakeTimeout: Duration = DEFAULT_HANDSHAKE_TIMEOUT,
    val stopTimeout: Duration = DEFAULT_STOP_TIMEOUT,
) {
    init {
        require(!idlePeriod.isNegative) { "Idle period must not be negative" }
        require(recycleRssBytes == null || recycleRssBytes > 0) { "Recycle limit must be positive" }
        require(workers >= 1) { "At least one worker" }
        require(heartbeat.toMillis() in 100..60_000) { "Heartbeat period out of range" }
        require(missedHeartbeats >= 1) { "At least one missed heartbeat" }
        require(!handshakeTimeout.isNegative && !handshakeTimeout.isZero) { "Handshake timeout must be positive" }
        require(!stopTimeout.isNegative) { "Stop timeout must not be negative" }
    }

    /** Workers actually used: the requested count clamped to 1..[availableProcessors]. */
    fun effectiveWorkers(availableProcessors: Int): Int = workers.coerceIn(1, availableProcessors.coerceAtLeast(1))

    companion object {
        val DEFAULT_IDLE_PERIOD: Duration = Duration.ofMinutes(10)
        const val DEFAULT_WORKERS = 2
        val DEFAULT_HEARTBEAT: Duration = Duration.ofSeconds(5)
        const val DEFAULT_MISSED_HEARTBEATS = 3
        val DEFAULT_HANDSHAKE_TIMEOUT: Duration = Duration.ofSeconds(30)
        val DEFAULT_STOP_TIMEOUT: Duration = Duration.ofSeconds(10)
    }
}
