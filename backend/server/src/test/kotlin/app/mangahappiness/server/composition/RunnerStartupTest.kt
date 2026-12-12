package app.mangahappiness.server.composition

import app.mangahappiness.server.testing.RunnerFixture
import app.mangahappiness.server.testing.TestImageEngines
import app.mangahappiness.server.testing.TestServer
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

class RunnerStartupTest {
    @TempDir
    lateinit var directory: Path

    @Test
    fun `the application does not come up when the runner cannot start`() {
        Files.writeString(RunnerFixture.outage(directory), "down")
        val failure =
            assertThrows<IllegalStateException> {
                MangaServer
                    .start(
                        TestServer.settings(directory, properties = mapOf("manga.runner-startup-check" to "true")),
                        TestImageEngines.withoutLibvips,
                    ).close()
            }
        assertTrue(failure.message!!.contains("RUNTIME_UNAVAILABLE"), failure.message)
    }

    @Test
    fun `the application starts with a working runner`() {
        MangaServer
            .start(
                TestServer.settings(directory, properties = mapOf("manga.runner-startup-check" to "true")),
                TestImageEngines.withoutLibvips,
            ).use { server ->
                assertTrue(server.port > 0)
                assertTrue(
                    server.components.sources.supervisor
                        .current() != null,
                    "the checked generation stays up until idle",
                )
            }
    }
}
