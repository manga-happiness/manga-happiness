package app.mangahappiness.infrastructure.images

import app.mangahappiness.application.ImageEngineFailure
import app.mangahappiness.application.models.ImageProbe
import app.mangahappiness.application.models.ImageSplitPart
import app.mangahappiness.application.ports.ImageSplitSession
import app.mangahappiness.domain.models.image.ImageEncoding
import app.mangahappiness.domain.models.image.ImageFormat
import java.io.IOException
import java.io.OutputStream
import java.time.Duration
import java.util.concurrent.Callable
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

internal class VipsSplitSession(
    private val process: Process,
    private val cancelled: () -> Boolean,
    private val cropTimeout: Duration,
    probeTimeout: Duration,
) : ImageSplitSession {
    private val io = Executors.newThreadPerTaskExecutor(Thread.ofVirtual().factory())
    private val input = process.inputStream.buffered()
    private val output = process.outputStream.bufferedWriter(Charsets.US_ASCII)
    private var deadline = System.nanoTime() + probeTimeout.toNanos()
    private var header: ImageProbe? = null
    private var writing = false

    init {
        io.submit { runCatching { process.errorStream.use { it.transferTo(OutputStream.nullOutputStream()) } } }
    }

    override val probe: ImageProbe get() = requireNotNull(header)

    fun inspect(format: ImageFormat) {
        val fields = exchange(::readRecord).split(' ')
        if (fields.size != 4 || fields.first() != "PAGE") invalid()
        val values = fields.drop(1).map { it.toIntOrNull()?.takeIf { value -> value > 0 } ?: invalid() }
        header = ImageProbe(format, values[0], values[1], values[2])
    }

    override fun write(parts: List<ImageSplitPart>): Int? {
        val budget = cropTimeout.toMillis().coerceAtMost(Int.MAX_VALUE.toLong()) * parts.size * 2
        val budgetMillis = budget.coerceIn(1, Int.MAX_VALUE.toLong())
        if (!writing) {
            deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(budgetMillis)
            writing = true
        }
        val answer =
            exchange {
                output.write("WRITE ${parts.size} $budgetMillis\n")
                for ((height, encoding) in parts) {
                    val format = checkNotNull(encoding.format)
                    val quality =
                        when (encoding) {
                            is ImageEncoding.Jpeg -> encoding.quality
                            is ImageEncoding.Webp -> encoding.quality
                            ImageEncoding.Png -> ImageEncoding.MAX_QUALITY
                            ImageEncoding.Keep -> error("A split part requires an output encoding")
                        }
                    output.write("$height ${format.extension} $quality\n")
                }
                output.flush()
                readRecord()
            }
        if (answer == "OK") return null
        return answer.removePrefix("PART ").toIntOrNull()?.takeIf { answer.startsWith("PART ") && it in parts.indices } ?: invalid()
    }

    override fun finish() {
        val exit =
            exchange {
                output.write("FINISH\n")
                output.flush()
                process.waitFor()
            }
        if (exit != 0) throw ImageEngineFailure(ImageEngineFailure.FAILED)
    }

    override fun close() {
        val interrupted = Thread.interrupted()
        try {
            if (process.isAlive) {
                // Docker forwards EOF to the in-container watchdog. Wait for it before removing files.
                io.submit { runCatching { process.outputStream.close() } }
                try {
                    process.onExit().get(2, TimeUnit.SECONDS)
                } catch (_: Exception) {
                    process.descendants().forEach { it.destroyForcibly() }
                    process.destroyForcibly().onExit().join()
                }
            }
        } finally {
            io.shutdownNow()
            if (interrupted) Thread.currentThread().interrupt()
        }
    }

    private fun readRecord(): String {
        val record = StringBuilder()
        repeat(96) {
            when (val byte = input.read()) {
                -1 -> if (record.isEmpty()) throw ImageEngineFailure(ImageEngineFailure.FAILED) else invalid()
                '\n'.code -> return record.toString()
                in 32..126 -> record.append(byte.toChar())
                else -> invalid()
            }
        }
        invalid()
    }

    private fun <T> exchange(action: () -> T): T {
        val response = io.submit(Callable(action))
        try {
            while (true) {
                if (cancelled() || Thread.currentThread().isInterrupted) throw ImageEngineFailure(ImageEngineFailure.CANCELLED)
                val remaining = deadline - System.nanoTime()
                if (remaining <= 0) throw ImageEngineFailure(ImageEngineFailure.TIMEOUT)
                try {
                    return response.get(minOf(remaining, TimeUnit.MILLISECONDS.toNanos(50)), TimeUnit.NANOSECONDS)
                } catch (_: TimeoutException) {
                    // Poll cancellation and the shared deadline while waiting for the child.
                }
            }
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            throw ImageEngineFailure(ImageEngineFailure.CANCELLED)
        } catch (failure: ExecutionException) {
            val cause = failure.cause
            throw if (cause is IOException) ImageEngineFailure(ImageEngineFailure.FAILED) else cause ?: failure
        } finally {
            if (!response.isDone) response.cancel(true)
        }
    }

    private fun invalid(): Nothing = throw ImageEngineFailure(ImageEngineFailure.INVALID_ANSWER)
}
