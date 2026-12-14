package app.mangahappiness.infrastructure.images

import app.mangahappiness.application.ImageEngineFailure
import app.mangahappiness.application.models.ImageRegion
import app.mangahappiness.application.models.ImageSplitPart
import app.mangahappiness.domain.models.image.ImageEncoding
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.time.Duration

/** The engine against stand-in commands: the startup check, exit codes, noisy output and cancellation. */
class VipsImageEngineTest {
    @TempDir
    lateinit var directory: Path

    @Test
    fun `the default command runs vips and vipsheader from the PATH`() {
        assertEquals(listOf("vips"), VipsCommand.of(null).tool("vips"))
        assertEquals(listOf("vipsheader"), VipsCommand.of("  ").tool("vipsheader"))
        assertEquals(listOf("vips"), VipsCommand.DEFAULT.tool("vips"))
        assertThrows<IllegalArgumentException> { VipsCommand.DEFAULT.tool("sh") }
    }

    @Test
    fun `the development prefix is split into arguments and a relative script becomes absolute`() {
        val script = Files.createDirectories(directory.resolve("scripts")).resolve("dev-vips.mjs")
        Files.writeString(script, "")
        val command = VipsCommand.of(" node\tscripts/dev-vips.mjs   --flag ", directory)
        assertEquals(listOf("node", script.normalize().toString(), "--flag", "vips"), command.tool("vips"))
        assertEquals(listOf("node", script.normalize().toString(), "--flag", "vipsheader"), command.tool("vipsheader"))
        assertEquals(listOf("docker", "exec", "-i", "box", "vips"), VipsCommand.of("docker exec -i box", directory).tool("vips"))
        assertFalse(command.toString().contains("dev-vips"), "the command is never printed")
    }

    @Test
    fun `libvips missing stops the startup check with the libvips section`() {
        val engine = VipsImageEngine(VipsCommand(listOf(directory.resolve("missing-vips").toString())), directory.resolve("downloads"))
        val failure = assertThrows<IllegalStateException> { engine.verify() }
        assertTrue(failure.message!!.contains(ImageEngineFailure.UNAVAILABLE), failure.message)
        assertTrue(failure.message!!.contains("libvips section of CONTRIBUTING.md"), failure.message)
    }

    @Test
    fun `libvips without WebP support stops the startup check naming the format`() {
        val downloads = directory.resolve("downloads")
        val failure = assertThrows<IllegalStateException> { fake("no-webp", downloads).verify() }
        assertTrue(failure.message!!.contains("cannot write WEBP images"), failure.message)
        assertTrue(failure.message!!.contains("libvips section of CONTRIBUTING.md"), failure.message)
        assertFalse(Files.exists(downloads.resolve("staging").resolve(".libvips-check")), "the check folder is removed")
    }

    @Test
    fun `libvips without PNG writing stops the startup check naming the format`() {
        val downloads = directory.resolve("downloads")
        val failure = assertThrows<IllegalStateException> { fake("no-png", downloads).verify() }
        assertTrue(failure.message!!.contains("cannot write PNG images"), failure.message)
        assertTrue(failure.message!!.contains("libvips section of CONTRIBUTING.md"), failure.message)
        assertFalse(Files.exists(downloads.resolve("staging").resolve(".libvips-check")), "the check folder is removed")
    }

    @Test
    fun `warnings on stderr do not fail a call that exits with zero`() {
        val downloads = directory.resolve("downloads")
        fake("ok", downloads).verify()
        assertFalse(Files.exists(downloads.resolve("staging").resolve(".libvips-check")), "the check folder is removed")
    }

    @Test
    fun `a missing splitter or invalid reply stops startup`() {
        for (mode in listOf("split-missing", "split-truncated")) {
            val downloads = directory.resolve(mode)
            val failure = assertThrows<IllegalStateException> { fake(mode, downloads).verify() }
            assertTrue(failure.message!!.contains("cannot split PNG images"), failure.message)
            assertFalse(Files.exists(downloads.resolve("staging/.libvips-check")))
        }
    }

    @Test
    fun `the noisy splitter inspects the page and writes all parts on the same pipe`() {
        val source = Path.of(javaClass.getResource("/libvips-check/pixel.png")!!.toURI())
        val parts = List(2) { ImageSplitPart(1, ImageEncoding.Jpeg(100)) }
        fake("split-noisy", directory).openSplit(source, directory) { false }.use { session ->
            assertEquals(2, session.probe.height)
            assertNull(session.write(parts))
            session.finish()
        }
        assertTrue(parts.withIndex().all { (index, part) -> Files.isRegularFile(directory.resolve(part.stagingName(index))) })
    }

    @Test
    fun `splitter inspection has a deadline and can be cancelled`() {
        val source = Path.of(javaClass.getResource("/libvips-check/pixel.png")!!.toURI())
        val engine = fake("split-slow", directory, probeTimeout = Duration.ofSeconds(2))
        val start = System.nanoTime()
        val cancelled =
            assertThrows<ImageEngineFailure> {
                engine.openSplit(source, directory) { System.nanoTime() - start >= Duration.ofMillis(350).toNanos() }
            }
        assertEquals(ImageEngineFailure.CANCELLED, cancelled.code)
        assertEquals(ImageEngineFailure.TIMEOUT, assertThrows<ImageEngineFailure> { engine.openSplit(source, directory) { false } }.code)
    }

    @Test
    fun `a full output pipe never blocks the engine`() {
        val source = Files.write(directory.resolve("source.png"), byteArrayOf(1))
        val destination = directory.resolve("out.jpg")
        fake("noisy", directory).render(source, destination, null, ImageEncoding.Jpeg(80)) { false }
        assertTrue(Files.size(destination) > 0)
    }

    @Test
    fun `cancellation stops the process and removes the incomplete destination`() {
        val source = Files.write(directory.resolve("source.png"), byteArrayOf(1))
        val destination = directory.resolve("part.jpg")
        val started = System.nanoTime()
        val failure =
            assertThrows<ImageEngineFailure> {
                fake("slow", directory).render(source, destination, ImageRegion(0, 0, 1, 1), ImageEncoding.Jpeg(100)) {
                    Files.exists(destination) || System.nanoTime() - started > Duration.ofSeconds(20).toNanos()
                }
            }
        assertEquals(ImageEngineFailure.CANCELLED, failure.code)
        assertFalse(Files.exists(destination), "no partial file")
    }

    @Test
    fun `a deadline stops the process and removes the incomplete destination`() {
        val source = Files.write(directory.resolve("source.png"), byteArrayOf(1))
        val destination = directory.resolve("late.webp")
        val engine = fake("slow", directory, copyTimeout = Duration.ofSeconds(2))
        val failure = assertThrows<ImageEngineFailure> { engine.render(source, destination, null, ImageEncoding.Webp(80)) { false } }
        assertEquals(ImageEngineFailure.TIMEOUT, failure.code)
        assertFalse(Files.exists(destination), "no partial file")
    }

    @Test
    fun `an output whose extension is not the encoding's format is refused before running anything`() {
        val engine = VipsImageEngine(VipsCommand(listOf(directory.resolve("missing-vips").toString())), directory)
        val source = directory.resolve("a.png")
        assertThrows<IllegalArgumentException> { engine.render(source, directory.resolve("b.png"), null, ImageEncoding.Jpeg(80)) { false } }
        assertThrows<IllegalArgumentException> { engine.render(source, directory.resolve("b.jpg"), null, ImageEncoding.Webp(80)) { false } }
        assertThrows<IllegalArgumentException> { engine.render(source, directory.resolve("b.jpg"), null, ImageEncoding.Keep) { false } }
        assertThrows<IllegalArgumentException> { engine.render(source, directory.resolve("b.jpg"), null, ImageEncoding.Png) { false } }
    }

    @Test
    fun `a file whose header announces no image is unsupported`() {
        val engine = VipsImageEngine(VipsCommand(listOf(directory.resolve("missing-vips").toString())), directory)
        val text = Files.writeString(directory.resolve("page.jpg"), "<html>challenge</html>")
        assertEquals(ImageEngineFailure.UNSUPPORTED_FORMAT, assertThrows<ImageEngineFailure> { engine.probe(text) }.code)
    }

    private fun fake(
        mode: String,
        downloads: Path,
        copyTimeout: Duration = Duration.ofMinutes(1),
        probeTimeout: Duration = Duration.ofSeconds(30),
    ): VipsImageEngine {
        val script = Path.of(javaClass.getResource("/vips/fake-vips.mjs")!!.toURI())
        val pixels = Path.of(javaClass.getResource("/libvips-check/pixel.jpg")!!.toURI()).parent
        return VipsImageEngine(
            VipsCommand(listOf("node", script.toString(), mode, pixels.toString())),
            downloads,
            copyTimeout = copyTimeout,
            probeTimeout = probeTimeout,
        )
    }
}
