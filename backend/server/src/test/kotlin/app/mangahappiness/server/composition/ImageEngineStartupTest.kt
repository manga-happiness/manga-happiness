package app.mangahappiness.server.composition

import app.mangahappiness.application.services.RealTimeImageConversion
import app.mangahappiness.infrastructure.images.VipsCommand
import app.mangahappiness.server.testing.TestImageEngines
import app.mangahappiness.server.testing.TestServer
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir
import java.net.ServerSocket
import java.nio.file.Files
import java.nio.file.Path

class ImageEngineStartupTest {
    @TempDir
    lateinit var directory: Path

    @Test
    fun `the libvips command is vips from the PATH unless the development prefix is set`() {
        assertEquals(listOf("vips"), ImageEngineSetup.command(emptyMap()).tool("vips"))
        assertEquals(listOf("vipsheader"), ImageEngineSetup.command(mapOf("MANGA_VIPS_COMMAND" to "")).tool("vipsheader"))
        val development = ImageEngineSetup.command(mapOf("MANGA_VIPS_COMMAND" to "docker  exec -i manga-happiness-dev-vips"))
        assertEquals(listOf("docker", "exec", "-i", "manga-happiness-dev-vips", "vips"), development.tool("vips"))
        assertEquals(listOf("docker", "exec", "-i", "manga-happiness-dev-vips", "vipsheader"), development.tool("vipsheader"))
    }

    @Test
    fun `the configuration has no key that replaces or disables libvips`() {
        val yaml = javaClass.getResourceAsStream("/application.yaml")!!.use { String(it.readAllBytes()) }
        listOf("vips", "VIPS", "image-engine").forEach { assertFalse(yaml.contains(it), "application.yaml mentions $it") }
    }

    @Test
    fun `the real-time conversion folder sits next to the image overflow folder and is cleared at startup`() {
        val business = directory.resolve("business").resolve("data")
        val leftover = Files.createDirectories(business.resolve("conversions")).resolve("0123456789abcdef0123456789abcdef-converted.jpg")
        Files.write(leftover, byteArrayOf(1))
        ApplicationComponents(TestServer.settings(directory), TestImageEngines.withoutLibvips).use { components ->
            assertFalse(Files.exists(leftover), "a previous process's conversion is deleted")
            assertTrue(Files.isDirectory(business.resolve("runner-image-overflow")))
            // The default limit of 2, held to the processors.
            assertEquals(minOf(2, Runtime.getRuntime().availableProcessors()), components.get<RealTimeImageConversion>().slotLimit)
        }
        // The development command's container mounts only the download directory: the folder goes there.
        val downloads = directory.resolve("downloads")
        assertNull(ImageEngineSetup.vips(downloads, VipsCommand.DEFAULT).reach)
        assertEquals(downloads, ImageEngineSetup.vips(downloads, VipsCommand(listOf("node", "dev-vips.mjs"))).reach)
    }

    @Test
    fun `libvips missing stops startup before any port opens`() {
        val port = ServerSocket(0).use { it.localPort }
        val settings = TestServer.settings(directory, properties = mapOf("manga.port" to port.toString()))
        val missing = VipsCommand(listOf(directory.resolve("missing-vips").toString()))
        val failure =
            assertThrows<IllegalStateException> {
                MangaServer.start(settings, { downloads -> ImageEngineSetup.vips(downloads, missing) }).close()
            }
        assertTrue(failure.message!!.contains("libvips"), failure.message)
        assertTrue(failure.message!!.contains("libvips section of CONTRIBUTING.md"), failure.message)
        // Nothing listened: the port is still free.
        ServerSocket(port).close()
        assertFalse(Files.exists(directory.resolve("downloads/.libvips-check")), "the check folder is removed")
    }
}
