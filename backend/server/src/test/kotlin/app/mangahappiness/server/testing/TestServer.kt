package app.mangahappiness.server.testing

import app.mangahappiness.server.composition.ApplicationComponents
import app.mangahappiness.server.composition.ImageEngineSetup
import app.mangahappiness.server.composition.MangaServer
import app.mangahappiness.server.composition.ServerSettings
import app.mangahappiness.server.http.components
import java.nio.file.Files
import java.nio.file.Path
import java.time.Clock

/** Looks up a composed application component by type, independently of the web framework. */
internal interface TestComponents {
    fun <T : Any> get(type: Class<T>): T
}

/**
 * A backend started for an HTTP test on a free port, with the scheduler disabled and the real
 * runner as its launch command (started only when a test needs it). Tests reach the application only through [base] and [components], so
 * the framework that serves the routes can change without rewriting them. [properties] override
 * configuration values by their `manga.*` keys.
 */
internal class TestServer private constructor(
    private val server: MangaServer,
) : AutoCloseable,
    TestComponents {
    val port: Int = server.port

    val base: String = "http://127.0.0.1:$port"

    val components: ApplicationComponents get() = server.components

    val application: io.ktor.server.application.Application get() = server.application

    override fun <T : Any> get(type: Class<T>): T = server.components.get(type)

    inline fun <reified T : Any> get(): T = get(T::class.java)

    override fun close() = server.close()

    companion object {
        /** Fixed key of the throwaway databases created by API tests; never a real deployment key. */
        const val SECRETS_KEY = "AAECAwQFBgcICQoLDA0ODxAREhMUFRYXGBkaGxwdHh8="

        /** The configuration of a test backend whose business data and downloads live under [directory]. */
        fun settings(
            directory: Path,
            downloads: Path = directory.resolve("downloads"),
            properties: Map<String, String> = emptyMap(),
        ): ServerSettings {
            // The real path: the static files refuse a path that differs from its real one, as a Windows
            // temporary directory named by its short (8.3) form, such as RUNNER~1 on CI, would.
            val static = Files.createDirectories(directory.resolve("static")).toRealPath()
            val index = static.resolve("index.html")
            if (Files.notExists(index)) Files.writeString(index, "<!doctype html><title>SPA</title>")
            val defaults =
                mapOf(
                    "manga.bind" to "127.0.0.1",
                    "manga.port" to "0",
                    "manga.secrets-key" to SECRETS_KEY,
                    "manga.data-directory" to directory.resolve("business").toString(),
                    "manga.download-directory" to downloads.toString(),
                    "manga.scheduler-enabled" to "false",
                    // Tests start the runner only when they use it; the startup check has its own test.
                    "manga.runner-startup-check" to "false",
                    "manga.static-directory" to static.toString(),
                ) + RunnerFixture.properties(directory)
            return ServerSettings(defaults + properties)
        }

        /**
         * Starts a backend whose business data and downloads live under [directory], with the image engine
         * [images] builds and [clock] for business records and chapter check planning.
         */
        fun start(
            directory: Path,
            downloads: Path = directory.resolve("downloads"),
            properties: Map<String, String> = emptyMap(),
            images: (Path) -> ImageEngineSetup = TestImageEngines.withoutLibvips,
            clock: Clock = Clock.systemDefaultZone(),
        ): TestServer = TestServer(MangaServer.start(settings(directory, downloads, properties), images, clock))
    }
}
