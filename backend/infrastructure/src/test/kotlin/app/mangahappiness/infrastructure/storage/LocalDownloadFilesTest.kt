package app.mangahappiness.infrastructure.storage

import app.mangahappiness.application.FileFailure
import app.mangahappiness.application.models.SourceImage
import app.mangahappiness.domain.models.download.DownloadPage
import app.mangahappiness.domain.models.source.SourceReference
import app.mangahappiness.infrastructure.runtime.client.RunnerControl
import app.mangahappiness.infrastructure.runtime.client.RunnerOperations
import app.mangahappiness.infrastructure.runtime.client.RunnerWait
import app.mangahappiness.infrastructure.runtime.images.ImageBufferSettings
import app.mangahappiness.infrastructure.runtime.images.ImageOperationBuffers
import app.mangahappiness.infrastructure.runtime.images.ImageOverflowStore
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.ByteArrayInputStream
import java.nio.file.Files
import java.nio.file.Path
import java.time.Duration
import java.util.concurrent.CopyOnWriteArrayList

class LocalDownloadFilesTest {
    @TempDir lateinit var directory: Path
    private val page =
        DownloadPage("job", "opaque/source/page", 0, SourceReference("source", "opaque/source/page", "{}"), operationId = "attempt")

    @Test
    fun `streams verified bytes atomically and detects later corruption and path traversal`() {
        val files = LocalDownloadFiles(directory.resolve("staging"))
        val stored = files.receive(page, DownloadCoordinatorTest.image()) { false }
        val complete = page.copy(fileName = stored.fileName, bytes = stored.bytes, checksum = stored.checksum)
        assertTrue(files.verify(complete))
        assertFalse(files.verify(complete.copy(fileName = "../outside.png")))
        Files.writeString(files.resolve(complete), "corrupt")
        assertFalse(files.verify(complete))
        assertThrows(FileFailure::class.java) { files.receive(page.copy(jobId = ".."), DownloadCoordinatorTest.image()) { false } }
    }

    @Test
    fun `truncated or html image bodies and cancellation leave no complete or partial file`() {
        val files = LocalDownloadFiles(directory.resolve("staging"))
        val bytes = DownloadCoordinatorTest.png()
        for (image in listOf(
            SourceImage("image/png", bytes.size + 1L, ByteArrayInputStream(bytes)),
            SourceImage("image/png", null, ByteArrayInputStream("<html>challenge</html>".toByteArray())),
            SourceImage("text/html", null, ByteArrayInputStream(bytes)),
        )) {
            assertThrows(FileFailure::class.java) { files.receive(page, image) { false } }
        }
        assertThrows(FileFailure::class.java) { files.receive(page, DownloadCoordinatorTest.image()) { true } }
        Files.list(directory.resolve("staging/job")).use { assertEquals(0, it.count()) }
    }

    @Test
    fun `an image followed by a line break or zeros is whole, but one cut or with data after its end is not`() {
        val files = LocalDownloadFiles(directory.resolve("staging"))
        val png = DownloadCoordinatorTest.png()
        val jpeg = TestImages.jpegHeader(8, 12)

        fun stored(
            bytes: ByteArray,
            type: String,
            index: Int,
        ) = runCatching {
            files.receive(
                page.copy(index = index, operationId = "pad-$index"),
                SourceImage(type, bytes.size.toLong(), ByteArrayInputStream(bytes)),
            ) {
                false
            }
        }
        val newline = byteArrayOf(0x0a)
        // Whole images with the padding tools and sites leave after the end, kept as they came.
        for ((index, bytes) in listOf(jpeg + newline, jpeg + byteArrayOf(0x0d, 0x0a), png + newline, png + ByteArray(512)).withIndex()) {
            val type = if (index < 2) "image/jpeg" else "image/png"
            val kept = stored(bytes, type, index).getOrThrow()
            assertEquals(bytes.size.toLong(), kept.bytes)
        }
        // Cut before the end marker, data after it, or more padding than any tool leaves: refused.
        for ((index, bytes) in listOf(
            png.copyOf(png.size - 12),
            jpeg.copyOf(jpeg.size - 2) + newline,
            png + "<html>".toByteArray(),
            png + ByteArray(4097),
        ).withIndex()) {
            val failure = stored(bytes, if (index == 1) "image/jpeg" else "image/png", 10 + index).exceptionOrNull()
            assertEquals("INVALID_IMAGE_BYTES", (failure as? FileFailure)?.code, "case $index")
        }
    }

    @Test
    fun `a page whose header is cut or has a zero dimension is invalid, while every format with a whole header is kept`() {
        val files = LocalDownloadFiles(directory.resolve("staging"))

        fun fixture(name: String) = javaClass.getResourceAsStream("/images/headers/$name")!!.use { it.readBytes() }

        fun receive(
            bytes: ByteArray,
            type: String,
        ) = files.receive(page, SourceImage(type, bytes.size.toLong(), ByteArrayInputStream(bytes))) { false }

        // Each keeps the signature and the end the byte checks look for, but the header ends before its dimensions.
        val png = fixture("image.png")
        val webp = fixture("lossy.webp").copyOf(24).also { it[4] = 16 }
        val jpeg = fixture("baseline.jpg")
        val frame = (2 until jpeg.size - 1).first { jpeg[it] == 0xff.toByte() && jpeg[it + 1] == 0xc0.toByte() }
        val cut =
            listOf(
                png.copyOf(20) + png.copyOfRange(png.size - 12, png.size) to "image/png",
                webp to "image/webp",
                jpeg.copyOf(frame + 5) + byteArrayOf(0xff.toByte(), 0xd9.toByte()) to "image/jpeg",
                png.copyOf().also {
                    it[16] = 0
                    it[17] = 0
                    it[18] = 0
                    it[19] = 0
                } to "image/png",
            )
        for ((bytes, type) in cut) {
            val failure = assertThrows(FileFailure::class.java) { receive(bytes, type) }
            assertEquals("INVALID_IMAGE_DIMENSIONS", failure.code, type)
        }
        Files.list(directory.resolve("staging/job")).use { assertEquals(0, it.count()) }

        for (name in listOf("baseline.jpg", "progressive.jpg", "image.png", "image.gif", "lossy.webp", "lossless.webp", "extended.webp")) {
            val extension = name.substringAfterLast('.')
            val stored = receive(fixture(name), "image/" + if (extension == "jpg") "jpeg" else extension)
            assertEquals(extension, stored.fileName.substringAfterLast('.'), name)
        }
    }

    private class Control : RunnerControl {
        val cancelled = CopyOnWriteArrayList<String>()

        override fun pause(operationId: String) = Unit

        override fun resume(operationId: String) = Unit

        override fun cancel(operationId: String) {
            cancelled += operationId
        }
    }

    private fun streamed(
        operations: RunnerOperations,
        operation: String,
        state: String,
        length: Int,
    ) = operations.update(
        1,
        buildJsonObject {
            put("operationId", operation)
            put("sourceId", "source")
            put("sourceRevision", "r1")
            put("method", "getImage")
            put("state", state)
            putJsonObject("stream") {
                put("contentType", "image/png")
                put("contentLength", length)
            }
        },
    )

    private fun count(directory: Path): Long = if (Files.isDirectory(directory)) Files.list(directory).use { it.count() } else 0

    @Test
    fun `download chunks are written once, straight into the job staging file, and promoted in place`() {
        val files = LocalDownloadFiles(directory.resolve("staging"))
        val temporary = directory.resolve("runner-download-staging")
        val operations =
            RunnerOperations(
                ImageOperationBuffers(
                    ImageOverflowStore(directory.resolve("overflow")) { Long.MAX_VALUE }.also { it.prepare() },
                    { ImageBufferSettings() },
                ),
                ImageOverflowStore(temporary) { Long.MAX_VALUE }.also { it.prepare() },
                downloads = files,
            )
        val bytes = DownloadCoordinatorTest.png()
        files.expect(page)
        operations.register("attempt", 1, RunnerWait.BACKGROUND, "getImage", "source", "r1", Control())
        streamed(operations, "attempt", "STREAMING", bytes.size)
        val half = bytes.size / 2
        operations.chunk(1, "attempt", bytes.copyOfRange(0, half))
        // The only file the bytes went to is the page's partial in the job staging folder.
        val partial = directory.resolve("staging/job/000001-attempt.stream.part")
        assertEquals(half.toLong(), Files.size(partial))
        assertEquals(0, count(temporary))
        operations.chunk(1, "attempt", bytes.copyOfRange(half, bytes.size))
        operations.streamEnd(1, "attempt")
        streamed(operations, "attempt", "STREAMED", bytes.size)

        val stored = operations.image("attempt", Duration.ofSeconds(5)).use { files.receive(page, it) { false } }
        assertArrayEquals(bytes, Files.readAllBytes(files.resolve(page.copy(fileName = stored.fileName))))
        assertFalse(Files.exists(partial), "the partial was moved, not copied")
        assertEquals(1, count(directory.resolve("staging/job")))
        assertEquals(0, count(temporary))
    }

    @Test
    fun `a streamed download that fails or exceeds the size limit is never promoted`() {
        val bytes = DownloadCoordinatorTest.png()
        val files = LocalDownloadFiles(directory.resolve("staging"), maxImageBytes = bytes.size - 1L)
        val operations =
            RunnerOperations(
                ImageOperationBuffers(
                    ImageOverflowStore(directory.resolve("overflow")) { Long.MAX_VALUE }.also { it.prepare() },
                    { ImageBufferSettings() },
                ),
                ImageOverflowStore(directory.resolve("tmp")) { Long.MAX_VALUE }.also { it.prepare() },
                downloads = files,
            )
        val control = Control()
        files.expect(page)
        operations.register("attempt", 1, RunnerWait.BACKGROUND, "getImage", "source", "r1", control)
        streamed(operations, "attempt", "STREAMING", bytes.size)
        operations.chunk(1, "attempt", bytes)
        assertEquals(listOf("attempt"), control.cancelled.toList(), "an oversized image cancels its operation")
        operations.streamEnd(1, "attempt")
        val failure =
            assertThrows(app.mangahappiness.application.SourceFailure::class.java) { operations.image("attempt", Duration.ofSeconds(5)) }
        assertEquals("IMAGE_TOO_LARGE", failure.code)
        assertEquals(0, count(directory.resolve("staging/job")))

        // A truncated stream (declared length larger than what arrived) fails promotion and leaves nothing.
        val second = page.copy(operationId = "second")
        val roomy = LocalDownloadFiles(directory.resolve("staging"))
        val other =
            RunnerOperations(
                ImageOperationBuffers(
                    ImageOverflowStore(directory.resolve("overflow2")) { Long.MAX_VALUE }.also { it.prepare() },
                    { ImageBufferSettings() },
                ),
                ImageOverflowStore(directory.resolve("tmp2")) { Long.MAX_VALUE }.also { it.prepare() },
                downloads = roomy,
            )
        roomy.expect(second)
        other.register("second", 1, RunnerWait.BACKGROUND, "getImage", "source", "r1", Control())
        streamed(other, "second", "STREAMING", bytes.size + 10)
        other.chunk(1, "second", bytes)
        other.streamEnd(1, "second")
        streamed(other, "second", "STREAMED", bytes.size + 10)
        other.image("second", Duration.ofSeconds(5)).use { image ->
            assertThrows(FileFailure::class.java) { roomy.receive(second, image) { false } }
        }
        assertEquals(0, count(directory.resolve("staging/job")))
    }
}
