package app.mangahappiness.infrastructure.logging

import app.mangahappiness.application.LogFeed
import app.mangahappiness.application.models.LogCursor
import app.mangahappiness.application.models.LogFilter
import app.mangahappiness.application.models.LogGap
import app.mangahappiness.application.models.LogLevel
import app.mangahappiness.application.models.LogOrigin
import app.mangahappiness.application.models.LogPage
import app.mangahappiness.application.models.LogRecord
import java.util.UUID
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * The recent log records of this process, bounded by an estimate of their size in bytes (two per
 * character plus a fixed cost per record, context entry and tag). Appending takes a short lock and
 * evicts from the front while the total is over the limit. Sequences grow by one per record within
 * one start ([runId]), so a record's position is its sequence minus the oldest one's. Nothing is
 * ever written to disk.
 */
class LogBuffer(
    limitBytes: Long,
    private val clock: () -> Long = System::currentTimeMillis,
    val runId: String = UUID.randomUUID().toString(),
) : LogFeed {
    private class Entry(
        val record: LogRecord,
        val bytes: Long,
    )

    private val lock = ReentrantLock()
    private val entries = ArrayDeque<Entry>()
    private var limit = limitBytes
    private var total = 0L
    private var nextSequence = 1L

    @Volatile private var head = 0L

    /** Adds one record, cutting [message] and [stack] together to [MAX_RECORD_CHARS]. */
    fun append(
        level: LogLevel,
        origin: LogOrigin,
        label: String?,
        logger: String,
        message: String,
        stack: String?,
        context: Map<String, String>,
        tags: Map<String, String>,
        truncated: Boolean,
    ) {
        val keptMessage = message.take(MAX_RECORD_CHARS)
        val keptStack = stack?.take(MAX_RECORD_CHARS - keptMessage.length)?.ifEmpty { null }
        val cut = truncated || keptMessage.length < message.length || (stack?.length ?: 0) > (keptStack?.length ?: 0)
        lock.withLock {
            val record =
                LogRecord(nextSequence, clock(), level, origin, label, logger, keptMessage, keptStack, context, tags, cut)
            val entry = Entry(record, estimate(record))
            entries.addLast(entry)
            total += entry.bytes
            head = nextSequence++
            evict()
        }
    }

    override fun resize(bytes: Long) {
        lock.withLock {
            limit = bytes
            evict()
        }
    }

    override fun revision(): Long = head

    /** Estimated bytes the buffer holds now. */
    fun size(): Long = lock.withLock { total }

    override fun page(
        filter: LogFilter,
        after: LogCursor?,
        before: LogCursor?,
        limit: Int,
    ): LogPage =
        lock.withLock {
            val newest = nextSequence - 1
            when {
                before != null && (before.runId != runId || before.sequence > nextSequence) -> {
                    backward(filter, nextSequence, limit, LogGap.RESET)
                }

                // Back in time down to [after], exclusive, when both bound the page (a clearing mark).
                before != null -> {
                    backward(filter, before.sequence, limit, null, after?.takeIf { it.runId == runId }?.sequence ?: 0)
                }

                after != null && (after.runId != runId || after.sequence > newest) -> {
                    backward(filter, nextSequence, limit, LogGap.RESET)
                }

                after != null && after.sequence + 1 < floor() -> {
                    backward(filter, nextSequence, limit, LogGap.RETENTION)
                }

                after != null -> {
                    forward(filter, after.sequence, limit)
                }

                else -> {
                    backward(filter, nextSequence, limit, null)
                }
            }
        }

    override fun export(
        filter: LogFilter,
        after: LogCursor?,
    ): Sequence<LogRecord> =
        sequence {
            var position = after?.takeIf { it.runId == runId }?.sequence ?: 0L
            val end = head
            while (position < end) {
                val block = mutableListOf<LogRecord>()
                lock.withLock {
                    val start = maxOf(position + 1, floor())
                    var index = (start - floor()).toInt()
                    var scanned = 0
                    position = start - 1
                    while (index < entries.size && scanned < EXPORT_SCAN && block.size < EXPORT_BLOCK) {
                        val record = entries[index++].record
                        if (record.sequence > end) break
                        scanned++
                        position = record.sequence
                        if (filter.matches(record)) block += record
                    }
                    // Past the last record (or the newest at the start): nothing more to read.
                    if (index >= entries.size || entries[index].record.sequence > end) position = end
                }
                yieldAll(block)
            }
        }

    private fun forward(
        filter: LogFilter,
        after: Long,
        limit: Int,
    ): LogPage {
        val found = mutableListOf<LogRecord>()
        var index = (after + 1 - floor()).toInt()
        while (index < entries.size && found.size < limit) {
            val record = entries[index++].record
            if (filter.matches(record)) found += record
        }
        val cursor = if (found.size == limit) found.last().sequence else nextSequence - 1
        return page(filter, found, cursor, null, 0)
    }

    /** The newest [limit] matches before sequence [before] and after [stop], in arrival order. */
    private fun backward(
        filter: LogFilter,
        before: Long,
        limit: Int,
        gap: LogGap?,
        stop: Long = 0,
    ): LogPage {
        val found = ArrayDeque<LogRecord>()
        val lowest = lowestIndex(stop)
        var index = (before - 1 - floor()).toInt().coerceAtMost(entries.size - 1)
        while (index >= lowest && found.size < limit) {
            val record = entries[index--].record
            if (filter.matches(record)) found.addFirst(record)
        }
        val cursor = if (before >= nextSequence) nextSequence - 1 else (found.lastOrNull()?.sequence ?: (before - 1))
        return page(filter, found.toList(), cursor.coerceAtLeast(0), gap, stop)
    }

    /** Index of the first record after sequence [stop]. */
    private fun lowestIndex(stop: Long): Int = (stop + 1 - floor()).coerceIn(0, entries.size.toLong()).toInt()

    private fun page(
        filter: LogFilter,
        records: List<LogRecord>,
        cursor: Long,
        gap: LogGap?,
        stop: Long,
    ): LogPage {
        val first = records.firstOrNull()?.sequence
        val hasOlder = first != null && (lowestIndex(stop) until (first - floor()).toInt()).any { filter.matches(entries[it].record) }
        return LogPage(
            records = records,
            cursor = LogCursor(runId, cursor),
            olderCursor = first?.let { LogCursor(runId, it) },
            hasOlder = hasOlder,
            gap = gap,
        )
    }

    private fun floor(): Long = entries.firstOrNull()?.record?.sequence ?: nextSequence

    private fun evict() {
        while (total > limit && entries.isNotEmpty()) {
            total -= entries.removeFirst().bytes
        }
    }

    private fun estimate(record: LogRecord): Long {
        var chars = record.message.length + (record.stack?.length ?: 0) + record.logger.length + (record.label?.length ?: 0)
        var count = 0
        for ((key, value) in record.context + record.tags) {
            chars += key.length + value.length
            count++
        }
        return RECORD_BYTES + count * ENTRY_BYTES + chars * 2L
    }

    companion object {
        /** Longest message and stack of one record together, in characters (64 KiB of text). */
        const val MAX_RECORD_CHARS = 64 * 1024
        private const val RECORD_BYTES = 160L
        private const val ENTRY_BYTES = 64L
        private const val EXPORT_BLOCK = 256
        private const val EXPORT_SCAN = 4096
    }
}
