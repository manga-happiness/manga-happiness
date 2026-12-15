package app.mangahappiness.infrastructure.runtime

import app.mangahappiness.application.models.BrowserUserAgentOrigin
import app.mangahappiness.application.models.OutboundNetworkRoute
import app.mangahappiness.infrastructure.runtime.client.RunnerClient
import app.mangahappiness.infrastructure.runtime.client.RunnerOperations
import app.mangahappiness.infrastructure.runtime.client.RunnerRevision
import app.mangahappiness.infrastructure.runtime.client.RunnerWait
import app.mangahappiness.infrastructure.runtime.images.ImageBufferSettings
import app.mangahappiness.infrastructure.runtime.images.ImageOperationBuffers
import app.mangahappiness.infrastructure.runtime.images.ImageOverflowStore
import app.mangahappiness.infrastructure.runtime.process.RunnerProcess
import app.mangahappiness.infrastructure.runtime.process.RunnerProcessLauncher
import app.mangahappiness.infrastructure.runtime.process.RunnerSupervisor
import app.mangahappiness.infrastructure.runtime.process.SystemRunnerProcessLauncher
import app.mangahappiness.infrastructure.runtime.solver.ProcessSolverBridge
import app.mangahappiness.infrastructure.runtime.solver.SolverProcessSettings
import com.sun.net.httpserver.HttpServer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assumptions.assumeFalse
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import org.junit.jupiter.api.io.TempDir
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FilterInputStream
import java.io.InputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.nio.file.Files
import java.nio.file.Path
import java.time.Duration
import java.util.concurrent.CopyOnWriteArrayList

/**
 * The real runner and the real solver (Chromium on its remote display) through the Kotlin solver bridge: a
 * source whose page list needs a browser collection runs to completion, and the cookie the page
 * sets never appears in any frame the JVM reads (it travels only in one-use delivery files).
 */
@Timeout(180)
class SolverBridgeIntegrationTest {
    @TempDir lateinit var directory: Path

    /** Copies every byte a child process writes to its stdout (the frames the JVM reads). */
    private class RecordingLauncher(
        private val delegate: RunnerProcessLauncher,
    ) : RunnerProcessLauncher {
        val commands = CopyOnWriteArrayList<List<String>>()
        private val captured = ByteArrayOutputStream()

        fun text(): String = synchronized(captured) { captured.toByteArray().toString(Charsets.ISO_8859_1) }

        override fun start(
            command: List<String>,
            environment: Map<String, String>,
            directory: Path,
        ): RunnerProcess {
            commands += command
            val process = delegate.start(command, environment, directory)
            val tee =
                object : FilterInputStream(process.stdout) {
                    override fun read(): Int = super.read().also { if (it >= 0) synchronized(captured) { captured.write(it) } }

                    override fun read(
                        buffer: ByteArray,
                        offset: Int,
                        length: Int,
                    ): Int =
                        super.read(buffer, offset, length).also {
                            if (it >
                                0
                            ) {
                                synchronized(captured) { captured.write(buffer, offset, it) }
                            }
                        }
                }
            return object : RunnerProcess by process {
                override val stdout: InputStream = tee
            }
        }
    }

    @Test
    fun `a solver reports FlareSolverr's User-Agent, or its own Chromium's without FlareSolverr`() {
        val flareSolverr = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0)
        flareSolverr.createContext("/") { exchange ->
            exchange.use {
                val body =
                    """{"msg":"FlareSolverr is ready!","version":"3.5.2","userAgent":"FlareSolverrTest/3 Chrome/150.0.0.0"}"""
                        .toByteArray()
                it.responseHeaders.add("Content-Type", "application/json")
                it.sendResponseHeaders(200, body.size.toLong())
                it.responseBody.write(body)
            }
        }
        flareSolverr.start()
        val environment = mapOf("MANGA_SOLVER_HEADLESS" to "true", "PLAYWRIGHT_BROWSERS_PATH" to browsersPath())
        try {
            val address = "http://127.0.0.1:${flareSolverr.address.port}"
            ProcessSolverBridge(
                RunnerHarness.launch,
                SystemRunnerProcessLauncher(),
                directory.resolve("runtime"),
                settings = { SolverProcessSettings(flareSolverrUrl = address) },
                extraEnvironment = environment,
            ).use { bridge ->
                val reported = bridge.probe()
                assertEquals("FlareSolverrTest/3 Chrome/150.0.0.0", reported.userAgent)
                assertEquals(BrowserUserAgentOrigin.FLARESOLVERR, reported.origin)
            }
        } finally {
            flareSolverr.stop(0)
        }
        ProcessSolverBridge(
            RunnerHarness.launch,
            SystemRunnerProcessLauncher(),
            directory.resolve("runtime"),
            extraEnvironment = environment,
        ).use {
            val reported = it.probe()
            assertEquals(BrowserUserAgentOrigin.BROWSER, reported.origin)
            assertTrue(CHROME.matches(reported.userAgent), "the challenge browser's own Chrome User-Agent")
        }
    }

    @Test
    fun `a browser collection runs through the bridge without cookie values in any frame`() {
        assumeTrue(remoteDisplayAvailable(), "Needs Linux with Xvfb and x11vnc")
        collect(mapOf("PLAYWRIGHT_BROWSERS_PATH" to browsersPath())) { done, base, launcher ->
            assertEquals("SUCCEEDED", done.text("state"), "operation: ${done["error"]}")
            assertTrue(done.toString().contains("$base/image/plain"))
            assertTrue(launcher.commands.any { it.last() == "solver" }, "a solver process served the browser")
            val frames = launcher.text()
            assertTrue(frames.contains("\"t\":\"open-browser\""), "the runner asked the backend for a browser")
            assertTrue(frames.contains("\"t\":\"browser-observation\""), "the solver's observations were relayed")
            assertFalse(frames.contains(COOKIE), "a frame the JVM read carries the page cookie")
        }
    }

    @Test
    fun `without a remote display a browser collection fails and starts no solver`() {
        assumeFalse(remoteDisplayAvailable(), "The host has a remote display")
        collect { done, _, launcher ->
            assertEquals("FAILED", done.text("state"))
            assertEquals("BROWSER_UNAVAILABLE", (done["error"] as JsonObject).text("code"))
            assertTrue(launcher.commands.none { it.last() == "solver" }, "no solver process can serve the browser")
            assertFalse(launcher.text().contains("\"t\":\"open-browser\""), "the runner asked for a browser nobody can open")
        }
    }

    /** Runs the page list of a source that needs a browser collection, and checks how it ended. */
    private fun collect(
        solverEnvironment: Map<String, String> = emptyMap(),
        verify: (done: JsonObject, base: String, launcher: RecordingLauncher) -> Unit,
    ) {
        val server = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0)
        val base = "http://127.0.0.1:${server.address.port}"
        server.createContext("/") { exchange ->
            exchange.use {
                when (it.requestURI.path) {
                    "/page" -> {
                        it.responseHeaders.add("Content-Type", "text/html")
                        it.responseHeaders.add("Set-Cookie", "browsersecret=$COOKIE; Path=/")
                        val body = """<html><body><img src="$base/image/plain"><img src="$base/blocked.png"></body></html>""".toByteArray()
                        it.sendResponseHeaders(200, body.size.toLong())
                        it.responseBody.write(body)
                    }

                    "/image/plain" -> {
                        it.responseHeaders.add("Content-Type", "image/png")
                        val body = byteArrayOf(0x89.toByte(), 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a)
                        it.sendResponseHeaders(200, body.size.toLong())
                        it.responseBody.write(body)
                    }

                    else -> {
                        it.sendResponseHeaders(404, -1)
                    }
                }
            }
        }
        server.start()
        val closeables = mutableListOf<AutoCloseable>()
        try {
            val packagesRoot = directory.resolve("packages")
            val runtimeDirectory = directory.resolve("runtime")
            val hash = "c".repeat(64)
            val files = Files.createDirectories(packagesRoot.resolve(hash).resolve("files"))
            Files.writeString(files.resolve("sources.json"), """{"sources":[$MANIFEST]}""")
            Files.writeString(files.resolve("index.mjs"), module(base))

            val launcher = RecordingLauncher(SystemRunnerProcessLauncher())
            val solver =
                ProcessSolverBridge(
                    RunnerHarness.launch,
                    launcher,
                    runtimeDirectory,
                    extraEnvironment = solverEnvironment,
                ).also { closeables += it }
            val operations =
                RunnerOperations(
                    ImageOperationBuffers(
                        ImageOverflowStore(directory.resolve("overflow")) { Long.MAX_VALUE }.also { it.prepare() },
                        { ImageBufferSettings() },
                    ),
                    ImageOverflowStore(directory.resolve("staging")) { Long.MAX_VALUE }.also { it.prepare() },
                )
            val supervisor =
                RunnerSupervisor(
                    RunnerHarness.launch,
                    launcher,
                    runtimeDirectory,
                    packagesRoot,
                    operations,
                    solver = solver,
                    sourceRoutes = { mapOf("test.browser" to OutboundNetworkRoute.DIRECT) },
                    userAgent = { RunnerHarness.USER_AGENT },
                ).also { closeables += it }
            val manifest = Json.parseToJsonElement(MANIFEST) as JsonObject
            val client =
                RunnerClient(supervisor, operations, { sourceId, revision -> RunnerRevision(sourceId, revision, hash, 1, manifest) })

            client.submit(
                "collect",
                "test.browser",
                "rev-1",
                "getPageList",
                Json.parseToJsonElement(
                    """{"chapter":{"sourceId":"test.browser","id":"c1","mangaId":"m1","name":"1","url":"$base/page","metadata":{}}}""",
                ),
                RunnerWait.INTERACTIVE,
                Duration.ofSeconds(120),
            )
            val done =
                client.await("collect", Duration.ofSeconds(150)) {
                    (it["state"] as? JsonPrimitive)?.content in setOf("SUCCEEDED", "FAILED", "EXPIRED", "CANCELLED")
                }
            verify(checkNotNull(done) { "The operation did not end" }, base, launcher)
        } finally {
            closeables.asReversed().forEach { runCatching { it.close() } }
            server.stop(0)
        }
    }

    private fun JsonObject.text(name: String): String? = (this[name] as? JsonPrimitive)?.content

    private companion object {
        /** Mirrors the runner's own check (`remote-display-available.ts`), with the PATH it inherits. */
        fun remoteDisplayAvailable(): Boolean {
            if (!System.getProperty("os.name").lowercase().startsWith("linux")) return false
            val folders =
                System
                    .getenv("PATH")
                    .orEmpty()
                    .split(File.pathSeparator)
                    .filter(String::isNotBlank)
            return listOf("Xvfb", "x11vnc").all { program -> folders.any { Files.isExecutable(Path.of(it, program)) } }
        }

        /**
         * Where the test machine's Playwright keeps Chromium. The solver gets the runtime directory as
         * its HOME, so Playwright's default cache under the real home must be named explicitly.
         */
        fun browsersPath(): String {
            System.getenv("PLAYWRIGHT_BROWSERS_PATH")?.takeIf(String::isNotBlank)?.let { return it }
            val home = Path.of(System.getProperty("user.home"))
            val os = System.getProperty("os.name").lowercase()
            return when {
                os.startsWith("windows") -> Path.of(System.getenv("LOCALAPPDATA") ?: home.resolve("AppData/Local").toString())
                os.startsWith("mac") -> home.resolve("Library/Caches")
                else -> System.getenv("XDG_CACHE_HOME")?.takeIf(String::isNotBlank)?.let(Path::of) ?: home.resolve(".cache")
            }.resolve("ms-playwright").toString()
        }

        const val COOKIE = "COOKIEVALUE123"

        val CHROME =
            Regex(
                "Mozilla/5\\.0 \\(X11; Linux x86_64\\) AppleWebKit/537\\.36 \\(KHTML, like Gecko\\) Chrome/\\d+\\.0\\.0\\.0 Safari/537\\.36",
            )

        const val MANIFEST =
            """{"manifestVersion":1,"id":"test.browser","name":"Browser source","language":"en-us","version":"1.0.0",""" +
                """"entrypoint":"index.mjs","capabilities":{"popular":false,"latestUpdates":false,"filters":false,""" +
                """"dynamicFilters":false,"preferences":true,"browserVerification":true,"imageUrlResolution":false}}"""

        /** The `browserModule` of `packages/extractor-runner/test/stdio-fixtures.ts`. */
        fun module(base: String): String =
            """
            import { defineSource } from '@manga-happiness/extractor-sdk';
            export const manifest = $MANIFEST;
            const base = ${Json.encodeToString(JsonPrimitive.serializer(), JsonPrimitive(base))};
            export const createSource = defineSource(manifest, (context) => ({
              async getSearchManga() { return { page: 1, hasNextPage: false, items: [] }; },
              async getMangaUpdate(input) { return { manga: input.manga }; },
              async getImage() { throw new Error('unused'); },
              async getPageList(chapter, options) {
                const collected = await context.browser.resolve({
                  url: base + '/page',
                  origin: base,
                  reason: 'Reader verification',
                  reference: { chapterId: chapter.id },
                  // This includes solver startup, a cold Chromium launch, and the relayed collector.
                  timeoutMs: 90000,
                  operationId: options?.operationId,
                  signal: options?.signal,
                  async collect(page, signal) {
                    const seen = [];
                    const stop = page.observeResources((resource) => { seen.push(resource.url); return resource.url.endsWith('/blocked.png'); });
                    await page.goto(base + '/page', signal);
                    const urls = await page.imageUrls();
                    stop();
                    return { urls, seen: seen.length };
                  },
                  validate: (result) => result.urls.length > 0,
                });
                return collected.urls.map((url, index) => ({ sourceId: manifest.id, id: chapter.id + ':' + index, chapterId: chapter.id, index, url, imageUrl: url, metadata: {} }));
              },
            }));
            export const sources = { [manifest.id]: { manifest, createSource } };
            """.trimIndent()
    }
}
