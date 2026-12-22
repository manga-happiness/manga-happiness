package app.mangahappiness.infrastructure.runtime.client

import app.mangahappiness.application.SourceFailure
import app.mangahappiness.application.models.SourceImage
import app.mangahappiness.infrastructure.runtime.images.DownloadStagingTarget
import app.mangahappiness.infrastructure.runtime.images.DownloadStagingTargets
import app.mangahappiness.infrastructure.runtime.images.ImageBufferException
import app.mangahappiness.infrastructure.runtime.images.ImageDirectSink
import app.mangahappiness.infrastructure.runtime.images.ImageOperationBuffer
import app.mangahappiness.infrastructure.runtime.images.ImageOperationBuffers
import app.mangahappiness.infrastructure.runtime.images.ImageOperationSink
import app.mangahappiness.infrastructure.runtime.images.ImageOverflowFile
import app.mangahappiness.infrastructure.runtime.images.ImageOverflowStore
import app.mangahappiness.infrastructure.runtime.images.StagedDownloadInput
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import java.io.FilterInputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.time.Duration
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * In-memory mirror of the operations the backend submitted, across generations. The runner pushes
 * every state change (`operation`), so nothing is polled: readers of the synchronous ports block
 * on [await] until the state they need arrives. Each record belongs to the generation it was sent
 * in; when that generation ends its unfinished records become `FAILED` with the retryable
 * `RUNTIME_UNAVAILABLE` and their transfers fail, so interactive callers get a retryable error and
 * the download queue applies its retry budget. Nothing from an ended generation is reconciled.
 *
 * Image bytes never wait for a consumer: `chunk` frames go to an [ImageOperationBuffer]
 * (interactive operations, memory window plus overflow file or `pause`) or to an [ImageDirectSink]
 * (background downloads), opened when the operation reports `STREAMING`. A download announced to
 * [downloads] streams straight into its job staging file, which the download files adapter then
 * promotes in place (one write); any other background image goes to a private [staging] file.
 */
class RunnerOperations(
    private val buffers: ImageOperationBuffers,
    private val staging: ImageOverflowStore,
    private val clock: () -> Long = System::currentTimeMillis,
    private val retention: Duration = DEFAULT_RETENTION,
    private val downloads: DownloadStagingTargets = DownloadStagingTargets { null },
) {
    private class Transfer(
        val contentType: String,
        val contentLength: Long?,
        val sink: ImageOperationSink,
        val buffer: ImageOperationBuffer?,
        val direct: ImageDirectSink?,
        val file: ImageOverflowFile?,
        val target: DownloadStagingTarget? = null,
    ) {
        var claimed = false
        var finished = false
    }

    private class Record(
        val id: String,
        val generation: Long,
        val wait: RunnerWait,
        val method: String,
        val sourceId: String,
        val sourceRevision: String,
        val control: RunnerControl,
    ) {
        var snapshot: JsonObject? = null
        var transfer: Transfer? = null
        var endedAt: Long? = null
        var cancelRequested = false
    }

    private val lock = ReentrantLock()
    private val changed = lock.newCondition()
    private val records = HashMap<String, Record>()

    /**
     * Registers an operation about to be sent in [generation]. False when the same identity is
     * already known in that generation (the runner returns its known state without running it
     * again); a record of an older generation is replaced.
     */
    fun register(
        id: String,
        generation: Long,
        wait: RunnerWait,
        method: String,
        sourceId: String,
        sourceRevision: String,
        control: RunnerControl,
    ): Boolean {
        val discarded =
            lock.withLock {
                val stale = prune()
                val known = records[id]
                if (known != null && known.generation == generation) return false
                known?.let { stale += it }
                records[id] = Record(id, generation, wait, method, sourceId, sourceRevision, control)
                stale
            }
        discarded.forEach(::discard)
        return true
    }

    /** A pushed snapshot of an operation of [generation]; unknown or stale ones are ignored. */
    fun update(
        generation: Long,
        operation: JsonObject,
    ) {
        val id = text(operation, "operationId") ?: return
        val state = text(operation, "state") ?: return
        var failed: Pair<Transfer, String>? = null
        var cancel: RunnerControl? = null
        lock.withLock {
            val record = records[id]?.takeIf { it.generation == generation && it.endedAt == null } ?: return
            if (record.snapshot == null && record.cancelRequested && state !in TERMINAL) cancel = record.control
            record.snapshot = operation
            if (!record.cancelRequested && state == STREAMING && record.transfer == null && record.method in IMAGE_METHODS) {
                record.transfer = open(record, operation)
            }
            if (state in TERMINAL) {
                record.endedAt = clock()
                val transfer = record.transfer
                if (transfer != null && !transfer.finished && state != STREAMED) {
                    transfer.finished = true
                    failed = transfer to errorCode(operation, FAILED_CODE)
                }
            }
            changed.signalAll()
        }
        cancel?.cancel(id)
        failed?.let { (transfer, code) -> transfer.sink.fail(code) }
    }

    /** One `chunk` payload; called on the channel reader thread and never blocks on a consumer. */
    fun chunk(
        generation: Long,
        operationId: String,
        bytes: ByteArray,
    ) {
        val transfer =
            lock.withLock {
                records[operationId]?.takeIf { it.generation == generation }?.transfer?.takeIf { !it.finished }
            } ?: return
        transfer.sink.append(bytes)
    }

    /** `stream-end`: the bytes of the operation are complete. */
    fun streamEnd(
        generation: Long,
        operationId: String,
    ) {
        val transfer =
            lock.withLock {
                val record = records[operationId]?.takeIf { it.generation == generation } ?: return
                record.transfer?.takeIf { !it.finished }?.also {
                    it.finished = true
                    changed.signalAll()
                }
            } ?: return
        transfer.sink.finish()
    }

    /**
     * The generation ended: unfinished operations fail with the retryable `RUNTIME_UNAVAILABLE`
     * (an open intervention is lost with them) and unfinished transfers fail. Completed transfers
     * already hold their bytes in the backend and stay available.
     */
    fun endGeneration(generation: Long) {
        val failed = mutableListOf<Transfer>()
        lock.withLock {
            val now = clock()
            for (record in records.values.filter { it.generation == generation }) {
                record.transfer?.takeIf { !it.finished }?.let {
                    it.finished = true
                    failed += it
                }
                if (record.endedAt == null) {
                    record.snapshot = ended(record)
                    record.endedAt = now
                }
            }
            changed.signalAll()
        }
        failed.forEach { it.sink.fail(RUNTIME_UNAVAILABLE) }
    }

    /** The last known snapshot of an operation, or null when it is unknown. */
    fun snapshot(id: String): JsonObject? = lock.withLock { records[id]?.snapshot }

    /** Generation an operation was sent in, or null when unknown. */
    fun generation(id: String): Long? = lock.withLock { records[id]?.generation }

    /**
     * Blocks until the snapshot of [id] satisfies [done] or [timeout] elapses; returns the last
     * snapshot (null when none arrived). Interruptible.
     */
    fun await(
        id: String,
        timeout: Duration,
        done: (JsonObject) -> Boolean,
    ): JsonObject? {
        var remaining = timeout.toNanos()
        lock.withLock {
            while (true) {
                val record = records[id] ?: return null
                val snapshot = record.snapshot
                if (snapshot != null && (done(snapshot) || record.endedAt != null)) return snapshot
                if (remaining <= 0) return snapshot
                remaining = changed.awaitNanos(remaining)
            }
        }
    }

    /** Operations of [generation] that still need the runner: unfinished ones and transfers in progress. */
    fun active(generation: Long): Int =
        lock.withLock {
            records.values.count { record ->
                record.generation == generation &&
                    (record.endedAt == null || record.transfer?.let { !it.finished } == true)
            }
        }

    /**
     * Hands the image of an operation to its single consumer. An interactive image is the live
     * buffer; a download image is read from its staging file once complete (waiting at most
     * [timeout], interruptibly) and deleted on close.
     */
    fun image(
        id: String,
        timeout: Duration,
    ): SourceImage {
        val transfer =
            lock.withLock {
                val record = records[id] ?: throw SourceFailure(OPERATION_NOT_FOUND)
                val transfer = record.transfer ?: throw SourceFailure(STREAM_NOT_READY, true)
                if (transfer.claimed) throw SourceFailure(STREAM_NOT_REPLAYABLE)
                transfer.claimed = true
                transfer
            }
        transfer.buffer?.let { return SourceImage(transfer.contentType, transfer.contentLength, it) }
        val direct = checkNotNull(transfer.direct)
        try {
            direct.result.get(timeout.toMillis(), TimeUnit.MILLISECONDS)
        } catch (failure: ExecutionException) {
            drop(transfer)
            val code = (failure.cause as? ImageBufferException)?.code ?: FAILED_CODE
            throw SourceFailure(code, code == RUNTIME_UNAVAILABLE)
        } catch (_: TimeoutException) {
            drop(transfer)
            throw SourceFailure("TIMEOUT", true)
        } catch (failure: InterruptedException) {
            drop(transfer)
            throw failure
        }
        // Already in the job staging: the download files adapter promotes it without another write.
        transfer.target?.let { return SourceImage(transfer.contentType, transfer.contentLength, StagedDownloadInput(it)) }
        val file = checkNotNull(transfer.file)
        val input =
            try {
                Files.newInputStream(file.path, NOFOLLOW_LINKS)
            } catch (_: IOException) {
                staging.delete(file)
                throw SourceFailure("RUNTIME_UNAVAILABLE", true)
            }
        val closed = AtomicBoolean()
        val stream =
            object : FilterInputStream(input) {
                override fun close() {
                    if (!closed.compareAndSet(false, true)) return
                    try {
                        super.close()
                    } finally {
                        staging.delete(file)
                    }
                }
            }
        return SourceImage(transfer.contentType, transfer.contentLength, stream)
    }

    /** Drops the backend side of an operation: its unclaimed transfer is failed and its bytes deleted. */
    fun discard(id: String) {
        val record = lock.withLock { records[id] } ?: return
        val transfer = lock.withLock { record.transfer?.takeIf { !it.claimed } }
        transfer?.let(::release)
    }

    /** Forgets an operation that was never sent. */
    fun forget(id: String) {
        val record = lock.withLock { records.remove(id) } ?: return
        discard(record)
    }

    /** The first snapshot confirms the runner can find the operation by id. */
    fun requestCancellation(id: String) {
        val control =
            lock.withLock {
                val record = records[id]?.takeIf { it.endedAt == null } ?: return
                record.cancelRequested = true
                record.control.takeIf { record.snapshot != null }
            }
        control?.cancel(id)
    }

    private fun open(
        record: Record,
        operation: JsonObject,
    ): Transfer {
        val stream = operation["stream"] as? JsonObject
        val contentType = (stream?.get("contentType") as? JsonPrimitive)?.content ?: "application/octet-stream"
        val length = (stream?.get("contentLength") as? JsonPrimitive)?.takeIf { !it.isString }?.longOrNull
        val id = record.id
        return if (record.wait == RunnerWait.INTERACTIVE) {
            val buffer =
                buffers.open(
                    onPause = { record.control.pause(id) },
                    onResume = { record.control.resume(id) },
                    onCancel = { record.control.cancel(id) },
                )
            Transfer(contentType, length, buffer, buffer, null, null)
        } else {
            val target = runCatching { downloads.open(id) }.getOrNull()
            if (target != null) {
                val sink = ImageDirectSink(target.channel, target.maxBytes) { record.control.cancel(id) }
                Transfer(contentType, length, sink, null, sink, null, target)
            } else {
                val file = staging.create()
                val sink = ImageDirectSink(file.channel) { record.control.cancel(id) }
                Transfer(contentType, length, sink, null, sink, file)
            }
        }
    }

    /** Removes records ended longer than [retention] ago; returns them so their files are released outside the lock. */
    private fun prune(): MutableList<Record> {
        val limit = clock() - retention.toMillis()
        val stale = records.values.filter { record -> record.endedAt?.let { it < limit } == true }.toMutableList()
        stale.forEach { records.remove(it.id) }
        return stale
    }

    private fun discard(record: Record) {
        record.transfer?.takeIf { !it.claimed }?.let(::release)
    }

    private fun release(transfer: Transfer) {
        val unfinished =
            lock.withLock {
                transfer.claimed = true
                val open = !transfer.finished
                transfer.finished = true
                open
            }
        if (unfinished) transfer.sink.fail(DISCARDED)
        transfer.buffer?.close()
        drop(transfer)
    }

    /** Deletes the bytes of a direct transfer that will not be handed over. */
    private fun drop(transfer: Transfer) {
        transfer.file?.let(staging::delete)
        transfer.target?.release()
    }

    private fun ended(record: Record): JsonObject {
        val error =
            buildJsonObject {
                put("code", RUNTIME_UNAVAILABLE)
                put("message", "The runner generation ended")
                put("retryable", true)
            }
        val base =
            record.snapshot ?: buildJsonObject {
                put("operationId", record.id)
                put("sourceId", record.sourceId)
                put("sourceRevision", record.sourceRevision)
                put("method", record.method)
            }
        return JsonObject(base + mapOf("state" to JsonPrimitive("FAILED"), "error" to error))
    }

    private fun errorCode(
        operation: JsonObject,
        fallback: String,
    ): String = ((operation["error"] as? JsonObject)?.get("code") as? JsonPrimitive)?.content ?: fallback

    private fun text(
        value: JsonObject,
        key: String,
    ): String? = (value[key] as? JsonPrimitive)?.takeIf { it.isString }?.content

    companion object {
        val DEFAULT_RETENTION: Duration = Duration.ofMinutes(10)
        const val RUNTIME_UNAVAILABLE = "RUNTIME_UNAVAILABLE"
        const val OPERATION_NOT_FOUND = "OPERATION_NOT_FOUND"
        const val STREAM_NOT_READY = "STREAM_NOT_READY"
        const val STREAM_NOT_REPLAYABLE = "STREAM_NOT_REPLAYABLE"
        private const val FAILED_CODE = "STREAM_FAILED"
        private const val DISCARDED = "CANCELLED"
        const val STREAMING = "STREAMING"
        const val STREAMED = "STREAMED"
        val TERMINAL = setOf("SUCCEEDED", "FAILED", "CANCELLED", "EXPIRED", "STREAMED", "STREAM_FAILED")
        val IMAGE_METHODS = setOf("getImage", "getCover", "getChapterThumbnail")
    }
}
