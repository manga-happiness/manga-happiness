package app.mangahappiness.server.composition

import app.mangahappiness.application.models.LogFilter
import app.mangahappiness.server.testing.TestImageEngines
import app.mangahappiness.server.testing.TestServer
import ch.qos.logback.classic.Level
import ch.qos.logback.classic.Logger
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.slf4j.LoggerFactory
import java.nio.file.Path

class StartupBannerTest {
    @TempDir
    lateinit var directory: Path

    @Test
    fun `the banner resource exists and holds only ASCII with LF line endings`() {
        val bytes = javaClass.classLoader.getResourceAsStream(StartupBanner.RESOURCE)?.use { it.readBytes() }
        assertNotNull(bytes, "the ${StartupBanner.RESOURCE} resource is missing")
        assertTrue(bytes!!.isNotEmpty(), "the banner is empty")
        val outside = bytes.withIndex().firstOrNull { (_, byte) -> byte < 0 }
        assertEquals(null, outside, "the banner has a byte outside ASCII at offset ${outside?.index}")
        assertTrue(bytes.none { it == '\r'.code.toByte() }, "the banner has CR line endings")
        assertEquals(bytes.toString(Charsets.US_ASCII), StartupBanner.text())
    }

    @Test
    fun `the banner is the record right after listening, before any background work`() {
        val settings =
            TestServer.settings(
                directory,
                properties =
                    mapOf(
                        "manga.scheduler-enabled" to "true",
                    ),
            )
        // The test configuration logs only errors; this test needs the backend's own records, the
        // background work's included.
        val backend = LoggerFactory.getLogger("app.mangahappiness") as Logger
        val level = backend.level
        backend.level = Level.INFO
        try {
            MangaServer.start(settings, TestImageEngines.withoutLibvips).use { server ->
                val records =
                    server.components.logs.buffer
                        .page(LogFilter(), null, null, 1_000)
                        .records
                val listening = records.indexOfFirst { it.message == "Manga Happiness listening on port ${server.port}" }
                assertTrue(listening >= 0, "no listening record")
                val next = records.getOrNull(listening + 1)
                assertNotNull(next, "no record after listening")
                assertEquals(MangaServer::class.java.name, next!!.logger)
                assertEquals("\n" + StartupBanner.text(), next.message)
            }
        } finally {
            backend.level = level
        }
    }
}
