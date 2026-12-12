package app.mangahappiness.infrastructure.runtime.images

import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.ByteArrayOutputStream
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import java.time.Duration
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.random.Random

class ImageOperationBufferTest {
    @TempDir
    lateinit var root: Path

    private val now = AtomicLong(0)
    private val pauses = AtomicInteger()
    private val resumes = AtomicInteger()
    private val cancels = CopyOnWriteArrayList<String>()

    private fun store(quota: Long = ImageBufferSettings.DEFAULT_OVERFLOW_QUOTA_BYTES): ImageOverflowStore =
        ImageOverflowStore(root.resolve("overflow")) { quota }.also { it.prepare() }

    private fun buffers(
        store: ImageOverflowStore,
        settings: ImageBufferSettings = ImageBufferSettings(),
    ) = ImageOperationBuffers(store, { settings }, now::get)

    private fun ImageOperationBuffers.open() = open({ pauses.incrementAndGet() }, { resumes.incrementAndGet() }, { cancels.add(it) })

    private fun data(size: Int): ByteArray = Random(size).nextBytes(size)

    private fun produce(
        sink: ImageOperationSink,
        bytes: ByteArray,
        chunk: Int = CHUNK,
        finish: Boolean = true,
    ) {
        var offset = 0
        while (offset < bytes.size) {
            val end = minOf(bytes.size, offset + chunk)
            sink.append(bytes.copyOfRange(offset, end))
            offset = end
        }
        if (finish) sink.finish()
    }

    /** Runs [action] on its own thread and fails when it does not complete promptly. */
    private fun promptly(action: () -> Unit) {
        val thread = Thread.ofPlatform().start(action)
        thread.join(Duration.ofSeconds(10))
        assertFalse(thread.isAlive, "producer blocked")
    }

    private fun overflowFiles(): List<Path> = Files.list(root.resolve("overflow")).use { it.toList() }

    @Test
    fun `slow client with overflow spills to a private file without blocking the producer`() {
        val store = store()
        val buffer = buffers(store).open()
        val bytes = data(5 * 1024 * 1024)
        promptly { produce(buffer, bytes) }
        assertTrue(buffer.spilling)
        assertEquals(1, overflowFiles().size)
        assertTrue(store.usedBytes > 0)
        assertEquals(0, pauses.get())

        val read = buffer.readAllBytes()
        assertArrayEquals(bytes, read)
        buffer.close()
        assertEquals(emptyList<Path>(), overflowFiles())
        assertEquals(0, store.usedBytes)
        assertEquals(emptyList<String>(), cancels)
    }

    @Test
    fun `slow client without overflow pauses once and resumes once after draining`() {
        val buffer = buffers(store(), ImageBufferSettings(overflowEnabled = false)).open()
        val bytes = data(WINDOW + CHUNK)
        // Three half chunks: the first two fill the window, the third one arrives in flight.
        promptly { produce(buffer, bytes.copyOfRange(0, WINDOW + CHUNK / 2), chunk = CHUNK / 2, finish = false) }
        assertEquals(1, pauses.get())
        assertEquals(0, resumes.get())
        assertEquals(emptyList<Path>(), overflowFiles())

        val out = ByteArrayOutputStream()
        val part = ByteArray(16 * 1024)
        while (resumes.get() == 0) {
            val count = buffer.read(part)
            out.write(part, 0, count)
        }
        assertEquals(1, resumes.get())
        out.write(buffer.readNBytes(buffer.available()))
        produce(buffer, bytes.copyOfRange(WINDOW + CHUNK / 2, bytes.size), chunk = CHUNK / 2)
        out.write(buffer.readAllBytes())
        assertArrayEquals(bytes, out.toByteArray())
        assertEquals(1, pauses.get())
        assertEquals(1, resumes.get())
        buffer.close()
        assertEquals(emptyList<String>(), cancels)
    }

    @Test
    fun `chunks beyond the in-flight allowance fail the transfer and cancel the operation`() {
        val buffer = buffers(store(), ImageBufferSettings(overflowEnabled = false)).open()
        promptly { produce(buffer, data(WINDOW + 4 * CHUNK), finish = false) }
        assertEquals(listOf(ImageBufferException.BUFFER_OVERFLOW), cancels)
        val failure = assertThrows(ImageBufferException::class.java) { buffer.read() }
        assertEquals(ImageBufferException.BUFFER_OVERFLOW, failure.code)
    }

    @Test
    fun `an exhausted quota makes new slow transfers pause instead of spilling`() {
        val store = store(quota = 2L * CHUNK)
        val group = buffers(store)
        val first = group.open()
        promptly { produce(first, data(WINDOW + 2 * CHUNK), finish = false) }
        assertTrue(first.spilling)
        assertEquals(0, pauses.get())
        assertEquals(2L * CHUNK, store.usedBytes)

        val second = group.open()
        promptly { produce(second, data(WINDOW + CHUNK), finish = false) }
        assertFalse(second.spilling)
        assertEquals(1, pauses.get())
        assertEquals(1, overflowFiles().size)

        first.close()
        second.close()
        assertEquals(0, store.usedBytes)
        assertEquals(emptyList<Path>(), overflowFiles())
    }

    @Test
    fun `a stalled client cancels the operation, deletes the file and fails the next read`() {
        val store = store()
        val group = buffers(store)
        val buffer = group.open()
        produce(buffer, data(WINDOW + 3 * CHUNK), finish = false)
        assertEquals(1, overflowFiles().size)

        now.addAndGet(Duration.ofSeconds(60).toNanos())
        assertEquals(0, group.sweepStalled())
        now.addAndGet(1)
        assertEquals(1, group.sweepStalled())

        assertEquals(listOf(ImageBufferException.STALLED_CLIENT), cancels)
        assertEquals(emptyList<Path>(), overflowFiles())
        assertEquals(0, store.usedBytes)
        assertEquals(0, group.liveCount)
        val failure = assertThrows(ImageBufferException::class.java) { buffer.read(ByteArray(10)) }
        assertEquals(ImageBufferException.STALLED_CLIENT, failure.code)
    }

    @Test
    fun `reads keep the client alive and an idle buffer with nothing pending never stalls`() {
        val group = buffers(store())
        val idle = group.open()
        val reading = group.open()
        produce(reading, data(WINDOW), finish = false)
        now.addAndGet(Duration.ofSeconds(50).toNanos())
        reading.read(ByteArray(1024))
        now.addAndGet(Duration.ofSeconds(50).toNanos())
        assertEquals(0, group.sweepStalled())
        assertEquals(emptyList<String>(), cancels)
        idle.close()
        reading.close()
        assertEquals(listOf(ImageBufferException.CLOSED, ImageBufferException.CLOSED), cancels)
    }

    @Test
    fun `a paused or stalled operation does not delay another one`() {
        val group = buffers(store(), ImageBufferSettings(overflowEnabled = false))
        val slow = group.open()
        val fast = group.open()
        val slowBytes = data(WINDOW + CHUNK)
        val fastBytes = data(WINDOW)
        promptly {
            produce(slow, slowBytes, finish = false)
            produce(fast, fastBytes)
        }
        assertEquals(1, pauses.get())
        assertArrayEquals(fastBytes, fast.readAllBytes())
        assertEquals(1, pauses.get())

        now.addAndGet(Duration.ofSeconds(61).toNanos())
        assertEquals(1, group.sweepStalled())
        assertEquals(listOf(ImageBufferException.STALLED_CLIENT), cancels)
    }

    @Test
    fun `a consumer waiting for bytes is woken by the producer and by the end`() {
        val buffer = buffers(store()).open()
        val bytes = data(3 * CHUNK)
        val result = CompletableFuture<ByteArray>()
        Thread.ofPlatform().start { result.complete(buffer.readAllBytes()) }
        Thread.sleep(50)
        produce(buffer, bytes)
        assertArrayEquals(bytes, result.get(10, TimeUnit.SECONDS))
    }

    @Test
    fun `a runner failure fails the reader and frees the file without cancelling`() {
        val store = store()
        val buffer = buffers(store).open()
        produce(buffer, data(WINDOW + CHUNK), finish = false)
        buffer.fail("SOURCE_UNAVAILABLE")
        assertEquals(emptyList<Path>(), overflowFiles())
        assertEquals(0, store.usedBytes)
        val failure = assertThrows(ImageBufferException::class.java) { buffer.read() }
        assertEquals("SOURCE_UNAVAILABLE", failure.code)
        buffer.close()
        assertEquals(emptyList<String>(), cancels)
    }

    @Test
    fun `a closed consumer cancels the running operation and later chunks are dropped`() {
        val store = store()
        val buffer = buffers(store).open()
        produce(buffer, data(WINDOW + CHUNK), finish = false)
        buffer.close()
        assertEquals(listOf(ImageBufferException.CLOSED), cancels)
        buffer.append(data(CHUNK))
        buffer.finish()
        assertEquals(emptyList<Path>(), overflowFiles())
        assertEquals(0, store.usedBytes)
        assertThrows(ImageBufferException::class.java) { buffer.read() }
    }

    @Test
    fun `a new operation uses the settings current when it opens`() {
        var current = ImageBufferSettings()
        val group = ImageOperationBuffers(store(), { current }, now::get)
        val spilling = group.open()
        current = ImageBufferSettings(overflowEnabled = false)
        val pausing = group.open()
        produce(spilling, data(WINDOW + CHUNK), finish = false)
        produce(pausing, data(WINDOW + CHUNK), finish = false)
        assertTrue(spilling.spilling)
        assertFalse(pausing.spilling)
        assertEquals(1, pauses.get())
    }

    @Test
    fun `the direct sink writes chunks straight to the staging channel`() {
        val target = root.resolve("staging.part")
        val bytes = data(3 * CHUNK + 17)
        FileChannel.open(target, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE).use { channel ->
            val sink = ImageDirectSink(channel) { cancels.add("write") }
            produce(sink, bytes)
            assertEquals(bytes.size.toLong(), sink.result.get())
        }
        assertArrayEquals(bytes, Files.readAllBytes(target))

        FileChannel.open(root.resolve("other.part"), StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE).use { channel ->
            val sink = ImageDirectSink(channel) { cancels.add("write") }
            sink.append(data(10))
            sink.fail("SOURCE_UNAVAILABLE")
            val failure = assertThrows(ExecutionException::class.java) { sink.result.get() }
            assertEquals("SOURCE_UNAVAILABLE", (failure.cause as ImageBufferException).code)
        }
        assertEquals(emptyList<String>(), cancels)
    }

    private companion object {
        const val WINDOW = ImageBufferSettings.DEFAULT_MEMORY_WINDOW_BYTES
        const val CHUNK = 256 * 1024
    }
}
