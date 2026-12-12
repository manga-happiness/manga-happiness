package app.mangahappiness.infrastructure.runtime

import app.mangahappiness.application.models.BrowserUserAgent
import app.mangahappiness.application.models.BrowserUserAgentOrigin
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

class FileBrowserUserAgentStoreTest {
    @TempDir lateinit var directory: Path

    @Test
    fun `keeps the shared User-Agent in the runtime volume across instances`() {
        val file = directory.resolve("runtime").resolve("browser-user-agent.json")
        val value = BrowserUserAgent("FlareSolverr/3 Chrome/150.0.0.0", BrowserUserAgentOrigin.FLARESOLVERR, 42)

        assertNull(FileBrowserUserAgentStore(file).browserUserAgent())
        FileBrowserUserAgentStore(file).saveBrowserUserAgent(value)
        assertEquals(value, FileBrowserUserAgentStore(file).browserUserAgent())
        FileBrowserUserAgentStore(file).saveBrowserUserAgent(value.copy(userAgent = "Browser/159", origin = BrowserUserAgentOrigin.BROWSER))
        assertEquals("Browser/159", FileBrowserUserAgentStore(file).browserUserAgent()?.userAgent)
        // Only the file itself remains: no temporary files left next to it.
        assertEquals(
            listOf("browser-user-agent.json"),
            Files.list(file.parent).use { files ->
                files.map { it.fileName.toString() }.toList()
            },
        )
    }

    @Test
    fun `reads an unknown shape as absent and never stores the image's stand-in`() {
        val file = directory.resolve("browser-user-agent.json")
        val store = FileBrowserUserAgentStore(file)

        Files.writeString(file, """{"userAgent":"X","origin":"IMAGE","observedAt":1}""")
        assertNull(store.browserUserAgent())
        Files.writeString(file, "{not json")
        assertNull(store.browserUserAgent())
        assertThrows<IllegalArgumentException> { store.saveBrowserUserAgent(BrowserUserAgent("Image/1", BrowserUserAgentOrigin.IMAGE, 0)) }
    }
}
