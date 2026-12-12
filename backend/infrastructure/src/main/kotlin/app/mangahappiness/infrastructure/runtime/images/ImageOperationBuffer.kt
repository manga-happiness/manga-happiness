package app.mangahappiness.infrastructure.runtime.images

import app.mangahappiness.infrastructure.runtime.channel.ProcessFrames
import java.io.IOException
import java.io.InputStream
import java.io.InterruptedIOException
import java.nio.ByteBuffer
import java.util.Objects
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * Bounded buffer between the channel reader thread (producer, through [ImageOperationSink]) and
 * one possibly slow consumer reading this [InputStream].
 *
 * The producer never waits: up to [ImageBufferSettings.memoryWindowBytes] stay in memory; beyond
 * that, bytes spill to one private overflow file of [overflow] while overflow is enabled and the
 * shared quota has room. Otherwise the buffer calls [onPause] once (the owner sends `pause` to
 * the runner) and still accepts chunks already in flight up to [inFlightAllowanceBytes] past the
 * window; more than that fails the transfer with [ImageBufferException.BUFFER_OVERFLOW]. Once the
 * consumer brings the pending bytes down to half the window, [onResume] is called once.
 *
 * Byte order is preserved: memory head, then the file, then a memory tail used only while the
 * file still holds unread bytes and cannot take more. A file drained by the consumer is truncated
 * and its quota returned; the file itself is deleted when the transfer ends (consumed to the end,
 * closed, failed or stalled) and is never reused by another operation.
 *
 * [checkStalled] (driven by [ImageOperationBuffers]) fails the transfer with
 * [ImageBufferException.STALLED_CLIENT] when bytes stayed pending without any consumer read for
 * longer than [ImageBufferSettings.stalledClientTimeout]. When the buffer itself ends a transfer
 * the runner is still producing (consumer close, stall, overflow), it calls [onCancel] with the
 * code so the owner cancels the runner operation.
 *
 * Callbacks run outside the buffer's lock — [onPause] on the producer thread, [onResume] on the
 * consumer thread, [onCancel] on whichever thread ended the transfer — and must not block.
 */
class ImageOperationBuffer(
    private val settings: ImageBufferSettings,
    private val overflow: ImageOverflowStore?,
    private val onPause: () -> Unit,
    private val onResume: () -> Unit,
    private val onCancel: (String) -> Unit,
    private val clock: () -> Long = System::nanoTime,
    private val inFlightAllowanceBytes: Int = DEFAULT_IN_FLIGHT_ALLOWANCE_BYTES,
    private val onReleased: (ImageOperationBuffer) -> Unit = {},
) : InputStream(),
    ImageOperationSink {
    private val lock = ReentrantLock()
    private val changed = lock.newCondition()
    private val window = settings.memoryWindowBytes.toLong()
    private val lowWater = window / 2
    private val timeoutNanos = settings.stalledClientTimeout.toNanos()
    private val spillAllowed = settings.overflowEnabled && overflow != null

    private val head = ArrayDeque<ByteArray>()
    private var headOffset = 0
    private val tail = ArrayDeque<ByteArray>()
    private var memoryBytes = 0L

    private var file: ImageOverflowFile? = null
    private var fileWritten = 0L
    private var fileRead = 0L
    private var reserved = 0L
    private var spillBroken = false

    private var producing = true
    private var finished = false
    private var failure: String? = null
    private var closed = false
    private var released = false
    private var paused = false
    private var progressAt = clock()

    init {
        require(inFlightAllowanceBytes >= 0)
    }

    /** Bytes received and not yet read by the consumer. */
    val pendingBytes: Long get() = lock.withLock { pending() }

    /** Whether the bytes beyond the window currently go to an overflow file. */
    val spilling: Boolean get() = lock.withLock { fileWritten > fileRead }

    override fun append(bytes: ByteArray) {
        if (bytes.isEmpty()) return
        var pause = false
        var cancel: String? = null
        lock.withLock {
            if (!producing) return
            if (pending() == 0L) progressAt = clock()
            val size = bytes.size.toLong()
            // True when the chunk had to stay in memory past what the window and the file can take.
            val needsPause =
                when {
                    tail.isNotEmpty() -> {
                        tail.addLast(bytes)
                        true
                    }

                    fileWritten > fileRead && spill(bytes) -> {
                        false
                    }

                    fileWritten > fileRead -> {
                        tail.addLast(bytes)
                        true
                    }

                    memoryBytes + size <= window -> {
                        head.addLast(bytes)
                        false
                    }

                    spill(bytes) -> {
                        false
                    }

                    else -> {
                        head.addLast(bytes)
                        true
                    }
                }
            if (head.lastOrNull() === bytes || tail.lastOrNull() === bytes) memoryBytes += size
            if (memoryBytes > window + inFlightAllowanceBytes) {
                cancel = end(ImageBufferException.BUFFER_OVERFLOW)
            } else if (needsPause && !paused) {
                paused = true
                pause = true
            }
            changed.signalAll()
        }
        if (pause) onPause()
        cancel?.let(onCancel)
    }

    override fun finish() {
        lock.withLock {
            if (!producing) return
            producing = false
            finished = true
            changed.signalAll()
        }
    }

    override fun fail(code: String) {
        lock.withLock {
            if (!producing) return
            producing = false
            failure = ImageBufferException(code).code
            release()
            changed.signalAll()
        }
    }

    /**
     * Fails the transfer with [ImageBufferException.STALLED_CLIENT] when bytes are pending and the
     * consumer has not read for longer than the timeout; returns whether it did.
     */
    fun checkStalled(): Boolean {
        val cancel: String?
        lock.withLock {
            if (released || pending() == 0L) return false
            if (clock() - progressAt <= timeoutNanos) return false
            val wasProducing = producing
            end(ImageBufferException.STALLED_CLIENT)
            cancel = if (wasProducing) ImageBufferException.STALLED_CLIENT else null
            changed.signalAll()
        }
        cancel?.let(onCancel)
        return true
    }

    override fun read(): Int {
        val one = ByteArray(1)
        return if (read(one, 0, 1) < 0) -1 else one[0].toInt() and BYTE_MASK
    }

    override fun read(
        target: ByteArray,
        offset: Int,
        length: Int,
    ): Int {
        Objects.checkFromIndexSize(offset, length, target.size)
        if (length == 0) return 0
        var resume = false
        val count: Int
        lock.withLock {
            while (true) {
                if (closed) throw ImageBufferException(ImageBufferException.CLOSED)
                failure?.let { throw ImageBufferException(it) }
                if (pending() > 0) break
                if (finished) {
                    release()
                    return -1
                }
                try {
                    changed.await()
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                    throw InterruptedIOException()
                }
            }
            count = take(target, offset, length)
            progressAt = clock()
            if (paused && producing && pending() <= lowWater) {
                paused = false
                resume = true
            }
        }
        if (resume) onResume()
        return count
    }

    override fun available(): Int = lock.withLock { pending().coerceAtMost(Int.MAX_VALUE.toLong()).toInt() }

    /** Ends the consumer side; while the runner is still producing this cancels the operation. */
    override fun close() {
        val cancel: Boolean
        lock.withLock {
            if (closed) return
            closed = true
            cancel = producing && failure == null
            producing = false
            release()
            changed.signalAll()
        }
        if (cancel) onCancel(ImageBufferException.CLOSED)
    }

    private fun pending(): Long = memoryBytes + (fileWritten - fileRead)

    /** Marks the transfer failed with [code] and frees everything; returns the code to cancel with. */
    private fun end(code: String): String {
        producing = false
        failure = code
        release()
        return code
    }

    private fun spill(bytes: ByteArray): Boolean {
        val store = overflow
        if (!spillAllowed || spillBroken || store == null) return false
        val size = bytes.size.toLong()
        if (!store.reserve(size)) return false
        try {
            val target = file ?: store.create().also { file = it }
            val buffer = ByteBuffer.wrap(bytes)
            var position = fileWritten
            while (buffer.hasRemaining()) position += target.channel.write(buffer, position)
        } catch (_: IOException) {
            store.release(size)
            spillBroken = true
            return false
        }
        fileWritten += size
        reserved += size
        return true
    }

    private fun take(
        target: ByteArray,
        offset: Int,
        length: Int,
    ): Int {
        if (head.isEmpty() && fileWritten == fileRead && tail.isNotEmpty()) {
            head.addAll(tail)
            tail.clear()
        }
        val first = head.firstOrNull()
        if (first != null) {
            val count = minOf(length, first.size - headOffset)
            System.arraycopy(first, headOffset, target, offset, count)
            headOffset += count
            memoryBytes -= count
            if (headOffset == first.size) {
                head.removeFirst()
                headOffset = 0
            }
            return count
        }
        return readFile(target, offset, length)
    }

    private fun readFile(
        target: ByteArray,
        offset: Int,
        length: Int,
    ): Int {
        val current = checkNotNull(file)
        val wanted = minOf(length.toLong(), fileWritten - fileRead).toInt()
        val buffer = ByteBuffer.wrap(target, offset, wanted)
        val count =
            try {
                current.channel.read(buffer, fileRead)
            } catch (_: IOException) {
                -1
            }
        if (count <= 0) {
            end(OVERFLOW_READ_FAILED)
            throw ImageBufferException(OVERFLOW_READ_FAILED)
        }
        fileRead += count
        if (fileRead == fileWritten) {
            try {
                current.channel.truncate(0)
                overflow?.release(reserved)
                reserved = 0
                fileWritten = 0
                fileRead = 0
            } catch (_: IOException) {
                // Keeps the reservation until the file is deleted.
            }
        }
        return count
    }

    private fun release() {
        if (released) return
        released = true
        head.clear()
        tail.clear()
        headOffset = 0
        memoryBytes = 0
        file?.let { current -> overflow?.delete(current) }
        file = null
        overflow?.release(reserved)
        reserved = 0
        fileWritten = 0
        fileRead = 0
        onReleased(this)
    }

    companion object {
        /** Chunks already in the pipe when `pause` arrives: two full chunks past the window. */
        const val DEFAULT_IN_FLIGHT_ALLOWANCE_BYTES = 2 * ProcessFrames.CHUNK_MAX_BYTES
        private const val OVERFLOW_READ_FAILED = "OVERFLOW_READ_FAILED"
        private const val BYTE_MASK = 0xff
    }
}
