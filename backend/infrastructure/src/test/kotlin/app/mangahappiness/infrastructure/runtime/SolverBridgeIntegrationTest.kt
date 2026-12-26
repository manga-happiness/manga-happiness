package app.mangahappiness.infrastructure.runtime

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
import java.io.File
import java.net.InetAddress
import java.net.InetSocketAddress
import java.nio.file.Files
import java.nio.file.Path
import java.time.Duration

/**
 * The real runner and the real solver (Chromium on its remote display) through the Kotlin solver bridge: a
 * source whose page list needs a browser collection runs to completion, and the cookie the page
 * sets never appears in any frame the JVM reads (it travels only in one-use delivery files).
 */
@Timeout(180)
class SolverBridgeIntegrationTest {
    @TempDir lateinit var directory: Path

    @Test
    fun `a browser collection runs through the bridge without cookie values in any frame`() {
        assumeTrue(TestBrowsers.remoteDisplayAvailable(), "Needs Linux with Xvfb and x11vnc")
        collect(mapOf("PLAYWRIGHT_BROWSERS_PATH" to TestBrowsers.path())) { done, base, launcher ->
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
        assumeFalse(TestBrowsers.remoteDisplayAvailable(), "The host has a remote display")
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
                    userAgent = RunnerHarness.USER_AGENT,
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
        const val COOKIE = "COOKIEVALUE123"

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
