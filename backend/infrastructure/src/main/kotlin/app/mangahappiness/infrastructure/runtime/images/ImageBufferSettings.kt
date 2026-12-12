package app.mangahappiness.infrastructure.runtime.images

import app.mangahappiness.infrastructure.runtime.channel.ProcessFrames
import java.time.Duration

/**
 * Limits of image delivery from the runner to backend consumers. A buffer snapshots the current
 * value when it opens, so changes apply to new operations only.
 *
 * - [overflowEnabled]: whether bytes beyond the memory window may go to a temporary file of the
 *   backend ([ImageOverflowStore]) instead of pausing the runner operation.
 * - [overflowQuotaBytes]: total bytes all overflow files may hold at once. The default, 512 MiB,
 *   covers about a hundred large pages waiting on slow clients; past it new slow transfers pause.
 * - [stalledClientTimeout]: how long a consumer may leave pending bytes unread before the
 *   operation is cancelled and its file deleted.
 * - [memoryWindowBytes]: bytes kept in memory per operation before spilling or pausing.
 */
data class ImageBufferSettings(
    val overflowEnabled: Boolean = true,
    val overflowQuotaBytes: Long = DEFAULT_OVERFLOW_QUOTA_BYTES,
    val stalledClientTimeout: Duration = DEFAULT_STALLED_CLIENT_TIMEOUT,
    val memoryWindowBytes: Int = DEFAULT_MEMORY_WINDOW_BYTES,
) {
    init {
        require(overflowQuotaBytes >= 0) { "Overflow quota must not be negative" }
        require(!stalledClientTimeout.isNegative && !stalledClientTimeout.isZero) { "Stalled client timeout must be positive" }
        require(memoryWindowBytes > 0) { "Memory window must be positive" }
    }

    companion object {
        const val DEFAULT_OVERFLOW_QUOTA_BYTES: Long = 512L * 1024 * 1024
        const val DEFAULT_MEMORY_WINDOW_BYTES: Int = ProcessFrames.CHUNK_MAX_BYTES
        val DEFAULT_STALLED_CLIENT_TIMEOUT: Duration = Duration.ofSeconds(60)
    }
}
