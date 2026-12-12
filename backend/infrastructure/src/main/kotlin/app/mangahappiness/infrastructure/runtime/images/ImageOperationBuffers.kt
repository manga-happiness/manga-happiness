package app.mangahappiness.infrastructure.runtime.images

import java.time.Duration
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

/**
 * Opens image transfer buffers with the current [settings] and watches the live ones for stalled
 * consumers. Each buffer snapshots the settings when it opens; [overflow] is shared by all of
 * them. [sweepStalled] is driven by [startWatchdog] in production and called directly in tests.
 */
class ImageOperationBuffers(
    private val overflow: ImageOverflowStore,
    private val settings: () -> ImageBufferSettings,
    private val clock: () -> Long = System::nanoTime,
) {
    private val live = ConcurrentHashMap.newKeySet<ImageOperationBuffer>()

    /** Number of transfers not yet released. */
    val liveCount: Int get() = live.size

    /**
     * A buffer for one reader image operation; see [ImageOperationBuffer] for when each callback
     * runs. The caller feeds it from the channel reader and hands it to the consumer as a stream.
     */
    fun open(
        onPause: () -> Unit,
        onResume: () -> Unit,
        onCancel: (String) -> Unit,
    ): ImageOperationBuffer {
        val buffer =
            ImageOperationBuffer(
                settings = settings(),
                overflow = overflow,
                onPause = onPause,
                onResume = onResume,
                onCancel = onCancel,
                clock = clock,
                onReleased = { live.remove(it) },
            )
        live.add(buffer)
        return buffer
    }

    /** Fails every live buffer whose consumer stalled; returns how many. */
    fun sweepStalled(): Int = live.count { it.checkStalled() }

    /** Runs [sweepStalled] every [period] on [executor]; cancel the returned future to stop. */
    fun startWatchdog(
        executor: ScheduledExecutorService,
        period: Duration = DEFAULT_SWEEP_PERIOD,
    ): ScheduledFuture<*> =
        executor.scheduleWithFixedDelay(
            { runCatching { sweepStalled() } },
            period.toMillis(),
            period.toMillis(),
            TimeUnit.MILLISECONDS,
        )

    companion object {
        val DEFAULT_SWEEP_PERIOD: Duration = Duration.ofSeconds(1)
    }
}
