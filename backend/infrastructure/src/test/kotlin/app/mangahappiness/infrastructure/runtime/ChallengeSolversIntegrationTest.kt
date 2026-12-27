package app.mangahappiness.infrastructure.runtime

import app.mangahappiness.application.models.OutboundNetworkRoute
import app.mangahappiness.domain.models.runner.ChallengeSolver
import app.mangahappiness.infrastructure.runtime.client.RunnerClient
import app.mangahappiness.infrastructure.runtime.client.RunnerOperations
import app.mangahappiness.infrastructure.runtime.client.RunnerRevision
import app.mangahappiness.infrastructure.runtime.client.RunnerWait
import app.mangahappiness.infrastructure.runtime.images.ImageBufferSettings
import app.mangahappiness.infrastructure.runtime.images.ImageOperationBuffers
import app.mangahappiness.infrastructure.runtime.images.ImageOverflowStore
import app.mangahappiness.infrastructure.runtime.process.RunnerSupervisor
import app.mangahappiness.infrastructure.runtime.process.SystemRunnerProcessLauncher
import app.mangahappiness.infrastructure.runtime.solver.ProcessSolverBridge
import app.mangahappiness.infrastructure.runtime.solver.SolverProcessSettings
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import org.junit.jupiter.api.io.TempDir
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.URI
import java.nio.file.Files
import java.nio.file.Path
import java.time.Duration
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors

/**
 * The real runner and solver processes against a local site that refuses the server, with fake services of the
 * FlareSolverr protocol: the next solver of the list, the pages a solver delivers and the call for a person.
 */
@Timeout(180)
class ChallengeSolversIntegrationTest {
    @TempDir lateinit var directory: Path

    private val closeables = mutableListOf<AutoCloseable>()

    @AfterEach
    fun close() {
        closeables.asReversed().forEach { runCatching { it.close() } }
    }

    private class Seen(
        val method: String,
        val path: String,
        val userAgent: String,
        val cookie: String,
    )

    private fun serve(answer: (HttpExchange) -> Unit): String {
        val server = HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0)
        val threads = Executors.newVirtualThreadPerTaskExecutor()
        server.executor = threads
        server.createContext("/") { exchange -> exchange.use(answer) }
        server.start()
        closeables +=
            AutoCloseable {
                server.stop(0)
                threads.close()
            }
        return "http://127.0.0.1:${server.address.port}"
    }

    /** Challenges every request without the clearance and the User-Agent of the solver it accepts. */
    private inner class Site {
        val requests = CopyOnWriteArrayList<Seen>()
        val base =
            serve { exchange ->
                val seen =
                    Seen(
                        exchange.requestMethod,
                        exchange.requestURI.path,
                        exchange.requestHeaders.getFirst("User-Agent").orEmpty(),
                        exchange.requestHeaders.getFirst("Cookie").orEmpty(),
                    )
                requests += seen
                exchange.requestBody.readAllBytes()
                if ("cf_clearance=good" in seen.cookie && seen.userAgent == FIREFOX) {
                    exchange.send(200, "text/html", page(seen.path))
                } else {
                    exchange.responseHeaders.add("cf-mitigated", "challenge")
                    exchange.send(403, "text/html", CHALLENGE)
                }
            }

        /** Another origin, which refuses nobody. */
        val images = serve { it.send(200, "image/png", IMAGE) }

        fun page(path: String): String =
            when (path) {
                "/search" -> {
                    """{"id":"work","title":"Found work"}"""
                }

                "/work" -> {
                    """<html><!-- $PAGE_MARKER --><body><h1>Found work</h1><a data-chapter="c1">Chapter 1</a></body></html>"""
                }

                "/chapter" -> {
                    """{"images":["$images/1.png"]}"""
                }

                else -> {
                    error("Unexpected page $path")
                }
            }
    }

    /**
     * A service of the FlareSolverr protocol whose browser opens [site]. It answers with [clearance], or without the
     * cookie when the site showed it no challenge, and always with the page, as a browser shows it.
     */
    private inner class FakeSolver(
        private val site: Site,
        private val userAgent: String,
        private val clearance: String?,
    ) {
        val asked = CopyOnWriteArrayList<JsonObject>()
        val url =
            serve { exchange ->
                val request = Json.parseToJsonElement(exchange.requestBody.readAllBytes().decodeToString()).jsonObject
                asked += request
                val target = request.getValue("url").jsonPrimitive.content
                val page = site.page(URI(target).path)
                val answer =
                    buildJsonObject {
                        put("status", "ok")
                        putJsonObject("solution") {
                            put("url", target)
                            put("status", 200)
                            put("userAgent", userAgent)
                            put("response", if (page.startsWith("{")) "<html><head></head><body><pre>$page</pre></body></html>" else page)
                            putJsonArray("cookies") {
                                add(cookie("theme", COOKIE_MARKER))
                                clearance?.let { add(cookie("cf_clearance", it)) }
                            }
                        }
                    }
                exchange.send(200, "application/json", answer.toString())
            }

        val commands get() = asked.map { "${it.text("cmd")} ${URI(it.text("url")!!).path}" }

        private fun cookie(
            name: String,
            value: String,
        ) = buildJsonObject {
            put("name", name)
            put("value", value)
            put("path", "/")
        }
    }

    /** The backend's side of both processes, with [solvers] in order. */
    private inner class Backend(
        site: Site,
        solvers: List<String>,
        delivers: Boolean,
    ) {
        val launcher = RecordingLauncher(SystemRunnerProcessLauncher())
        val runtimeDirectory: Path = directory.resolve("runtime")
        private val supervisor: RunnerSupervisor
        val client: RunnerClient

        init {
            val packagesRoot = directory.resolve("packages")
            val hash = "d".repeat(64)
            val files = Files.createDirectories(packagesRoot.resolve(hash).resolve("files"))
            Files.writeString(files.resolve("sources.json"), """{"sources":[$MANIFEST]}""")
            Files.writeString(files.resolve("index.mjs"), module(site.base))
            val list = solvers.mapIndexed { index, url -> ChallengeSolver("s${index + 1}", "Solver ${index + 1}", url) }
            val bridge =
                ProcessSolverBridge(
                    RunnerHarness.launch,
                    launcher,
                    runtimeDirectory,
                    settings = { SolverProcessSettings(solvers = list) },
                    extraEnvironment = mapOf("PLAYWRIGHT_BROWSERS_PATH" to TestBrowsers.path()),
                ).also { closeables += it }
            val operations =
                RunnerOperations(
                    ImageOperationBuffers(
                        ImageOverflowStore(directory.resolve("overflow")) { Long.MAX_VALUE }.also { it.prepare() },
                        { ImageBufferSettings() },
                    ),
                    ImageOverflowStore(directory.resolve("staging")) { Long.MAX_VALUE }.also { it.prepare() },
                )
            supervisor =
                RunnerSupervisor(
                    RunnerHarness.launch,
                    launcher,
                    runtimeDirectory,
                    packagesRoot,
                    operations,
                    solver = bridge,
                    sourceRoutes = { mapOf(SOURCE to OutboundNetworkRoute.DIRECT) },
                    userAgent = RunnerHarness.USER_AGENT,
                    pageDeliverySources = { if (delivers) setOf(SOURCE) else emptySet() },
                ).also { closeables += it }
            val manifest = Json.parseToJsonElement(MANIFEST).jsonObject
            client = RunnerClient(supervisor, operations, { source, revision -> RunnerRevision(source, revision, hash, 1, manifest) })
        }

        fun submit(
            method: String,
            input: String,
        ) = client.submit(
            method,
            SOURCE,
            "rev-1",
            method,
            Json.parseToJsonElement(input),
            RunnerWait.INTERACTIVE,
            Duration.ofSeconds(90),
        )

        /** Runs one operation to its end and returns its snapshot. */
        fun run(
            method: String,
            input: String,
        ): JsonObject {
            submit(method, input)
            return checkNotNull(client.await(method, Duration.ofSeconds(100)) { it.text("state") in ENDED }) { "$method did not end" }
        }

        fun result(
            method: String,
            input: String,
        ): JsonElement {
            val done = run(method, input)
            assertEquals("SUCCEEDED", done.text("state"), "$method: ${done["error"]}")
            return done.getValue("result")
        }

        fun session(): JsonObject = checkNotNull(client.running()).sessions().single()

        /** The session once [ready] holds for it, waiting for the runner's session events; fails after 30 seconds. */
        fun awaitSession(ready: (JsonObject) -> Boolean): JsonObject {
            val deadline = System.nanoTime() + Duration.ofSeconds(30).toNanos()
            while (true) {
                val current = session()
                if (ready(current)) return current
                assertTrue(System.nanoTime() < deadline, "the session never became ready: $current")
                Thread.sleep(50)
            }
        }

        fun interventions(): List<JsonObject> = checkNotNull(client.running()).interventions()
    }

    @Test
    fun `the next solver gets the source through when the solution of the first is refused`() {
        val site = Site()
        val refused = FakeSolver(site, CHROME, "refused")
        val accepted = FakeSolver(site, FIREFOX, "good")
        val backend = Backend(site, listOf(refused.url, accepted.url), delivers = true)

        val found = backend.result("getSearchManga", SEARCH)

        assertEquals(
            listOf("Found work"),
            found.jsonObject
                .getValue("items")
                .jsonArray
                .map { it.jsonObject.text("title") },
        )
        assertEquals(listOf(1, 1), listOf(refused, accepted).map { it.asked.size })
        assertFalse(
            accepted.asked
                .single()
                .toString()
                .contains("cf_clearance"),
            "a refused clearance reached the next solver",
        )
        // The source follows the solver that got it through, with its User-Agent and its cookies. The
        // session reaches the backend in its own runner event, which may arrive after the result.
        val session = backend.awaitSession { it.text("status") == "ACTIVE" }
        assertEquals("SOLVER", session.text("userAgentOrigin"))
        assertEnded(backend, "RESOLVED")
        assertEquals(FIREFOX, site.requests.last().userAgent)
        assertNothingLeaked(backend)
    }

    @Test
    fun `a solver delivers the pages of an allowed source while the site refuses the server`() {
        val site = Site()
        val clear = FakeSolver(site, CHROME, clearance = null)
        val refused = FakeSolver(site, FIREFOX, "refused")
        val backend = Backend(site, listOf(clear.url, refused.url), delivers = true)

        val found = backend.result("getSearchManga", SEARCH)
        val update = backend.result("getMangaUpdate", """{"manga":$WORK,"fetchDetails":true,"fetchChapters":true}""")
        val pages = backend.result("getPageList", """{"chapter":$CHAPTER}""")

        assertEquals(
            listOf("Found work"),
            found.jsonObject
                .getValue("items")
                .jsonArray
                .map { it.jsonObject.text("title") },
        )
        assertEquals(
            listOf("Chapter 1"),
            update.jsonObject
                .getValue("chapters")
                .jsonArray
                .map { it.jsonObject.text("name") },
        )
        assertEquals(listOf("${site.images}/1.png"), pages.jsonArray.map { it.jsonObject.text("imageUrl") })

        // Every solver was tried once, and the first that opened the site delivers, forms included.
        assertEquals(1, refused.asked.size)
        assertEquals(listOf("request.post /search", "request.get /work", "request.get /chapter"), clear.commands.drop(1))
        assertEquals("q=Found", clear.asked[1].text("postData"))
        // The server always asks first, as itself.
        assertEquals(listOf("/work", "/chapter"), site.requests.map { it.path }.takeLast(2))
        assertEquals(RunnerHarness.USER_AGENT, site.requests.last().userAgent)
        assertFalse(
            site.requests
                .last()
                .cookie
                .contains("cf_clearance"),
        )

        // An image of another origin comes straight from it.
        backend.submit("getImage", """{"page":${pages.jsonArray.single()}}""")
        backend.client.await("getImage", Duration.ofSeconds(30)) { it.text("state") != "RUNNING" }
        backend.client.image("getImage").use { assertArrayEquals(IMAGE, it.input.readAllBytes()) }
        assertEquals(4, clear.asked.size)

        assertEnded(backend, "PAGES_DELIVERED")
        val session = backend.session()
        assertEquals("UNVALIDATED", session.text("status"))
        assertEquals("SHARED", session.text("userAgentOrigin"))
        val delivery = checkNotNull(session["pageDelivery"]).jsonObject
        assertEquals("Solver 1", delivery.getValue("solver").jsonObject.text("name"))
        assertNotNull(delivery["until"])
        assertNothingLeaked(backend)
    }

    @Test
    fun `a person is called after every solver was tried`() {
        val site = Site()
        val offline = ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { "http://127.0.0.1:${it.localPort}" }
        val refused = FakeSolver(site, FIREFOX, "refused")
        val backend = Backend(site, listOf(offline, refused.url), delivers = false)

        if (TestBrowsers.remoteDisplayAvailable()) {
            backend.submit("getSearchManga", SEARCH)
            val deadline = System.nanoTime() + Duration.ofSeconds(80).toNanos()
            while (backend.interventions().none { it.text("state") == "WAITING_FOR_HUMAN" }) {
                assertTrue(System.nanoTime() < deadline, "no person was called: ${backend.interventions()}")
                Thread.sleep(100)
            }
            // The person's browser is the shared one, never the solver's.
            assertEquals("SHARED", backend.session().text("userAgentOrigin"))
        } else {
            val done = backend.run("getSearchManga", SEARCH)
            assertEquals("FAILED", done.text("state"))
            // The site challenged every solution and this host cannot show a browser to a person.
            assertEquals("CHALLENGE_REPLAY_BLOCKED", done.getValue("error").jsonObject.text("code"))
        }
        assertEquals(1, refused.asked.size, "each solver is tried once")
        assertNothingLeaked(backend)
    }

    /** The verification ended for [reason]. A host that cannot show a browser to a person publishes none. */
    private fun assertEnded(
        backend: Backend,
        reason: String,
    ) = assertEquals(
        if (TestBrowsers.remoteDisplayAvailable()) listOf(reason) else emptyList(),
        backend.interventions().map { it.text("endReason") },
    )

    /** No cookie or page crossed the JVM, and nothing of them stayed on disk. */
    private fun assertNothingLeaked(backend: Backend) {
        val frames = backend.launcher.text()
        for (secret in listOf("cf_clearance", COOKIE_MARKER, PAGE_MARKER)) assertFalse(frames.contains(secret), "a frame carries $secret")
        val left =
            Files.walk(backend.runtimeDirectory).use { files ->
                files
                    .filter {
                        it.toString().contains("deliver") &&
                            Files.isRegularFile(it)
                    }.toList()
            }
        assertEquals(emptyList<Path>(), left)
    }

    private companion object {
        const val SOURCE = "test.challenged"
        const val CHROME = "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/149.0.0.0 Safari/537.36"
        const val FIREFOX = "Mozilla/5.0 (X11; Linux x86_64; rv:150.0) Gecko/20100101 Firefox/150.0"
        const val COOKIE_MARKER = "COOKIEVALUE456"
        const val PAGE_MARKER = "PAGEBODY789"
        const val CHALLENGE =
            "<html><head><title>Just a moment...</title><script>window._cf_chl_opt = {cType: 'managed'};</script>" +
                "</head></html>"
        val IMAGE = byteArrayOf(0x89.toByte(), 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a)
        val ENDED = setOf("SUCCEEDED", "FAILED", "EXPIRED", "CANCELLED")

        const val SEARCH = """{"page":1,"query":"Found"}"""
        const val WORK = """{"sourceId":"$SOURCE","id":"work","title":"Found work","url":"http://site.test/work","metadata":{}}"""
        const val CHAPTER =
            """{"sourceId":"$SOURCE","id":"c1","mangaId":"work","name":"Chapter 1","url":"http://site.test/chapter","metadata":{}}"""

        const val MANIFEST =
            """{"manifestVersion":1,"id":"$SOURCE","name":"Challenged source","language":"en-us","version":"1.0.0",""" +
                """"entrypoint":"index.mjs","capabilities":{"popular":false,"latestUpdates":false,"filters":false,""" +
                """"dynamicFilters":false,"preferences":false,"browserVerification":false,"imageUrlResolution":false}}"""

        fun JsonObject.text(name: String): String? = (this[name] as? JsonPrimitive)?.content

        fun HttpExchange.send(
            status: Int,
            type: String,
            body: String,
        ) = send(status, type, body.toByteArray())

        fun HttpExchange.send(
            status: Int,
            type: String,
            body: ByteArray,
        ) {
            responseHeaders.add("Content-Type", type)
            sendResponseHeaders(status, body.size.toLong())
            responseBody.write(body)
        }

        /** A source that searches with a form, reads HTML details and takes its images from another origin. */
        fun module(base: String): String =
            """
            import { defineSource, readImageResponse } from '@manga-happiness/extractor-sdk';
            export const manifest = $MANIFEST;
            const base = ${Json.encodeToString(JsonPrimitive.serializer(), JsonPrimitive(base))};
            export const createSource = defineSource(manifest, (context) => {
              const read = async (path, options, request) =>
                (await context.http.request({ url: base + path, destination: 'document', signal: options?.signal, ...request })).text();
              return {
                async getSearchManga(input, options) {
                  const found = JSON.parse(await read('/search', options, {
                    method: 'POST',
                    headers: { 'content-type': 'application/x-www-form-urlencoded' },
                    body: 'q=' + encodeURIComponent(input.query),
                    destination: 'empty',
                  }));
                  const items = [{ sourceId: manifest.id, id: found.id, title: found.title, url: base + '/work', metadata: {} }];
                  return { page: 1, hasNextPage: false, items };
                },
                async getMangaUpdate(input, options) {
                  const html = await read('/work', options);
                  const chapters = [...html.matchAll(/data-chapter="(.*?)">(.*?)</g)].map(([, id, name]) => (
                    { sourceId: manifest.id, id, mangaId: input.manga.id, name, url: base + '/chapter', metadata: {} }));
                  return { manga: { ...input.manga, title: html.match(/<h1>(.*?)</)[1] }, chapters };
                },
                async getPageList(chapter, options) {
                  const { images } = JSON.parse(await read('/chapter', options));
                  const page = { sourceId: manifest.id, chapterId: chapter.id, url: base + '/chapter', metadata: {} };
                  return images.map((imageUrl, index) => ({ ...page, id: chapter.id + ':' + index, index, imageUrl }));
                },
                async getImage(page, options) {
                  const request = { url: page.imageUrl, destination: 'image', signal: options?.signal };
                  return readImageResponse(await context.http.request(request), page.imageUrl);
                },
              };
            });
            export const sources = { [manifest.id]: { manifest, createSource } };
            """.trimIndent()
    }
}
