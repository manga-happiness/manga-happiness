package app.mangahappiness.infrastructure.distribution

import app.mangahappiness.application.DistributionFailure
import app.mangahappiness.application.RepositoryHeader
import com.sun.net.httpserver.HttpServer
import io.ktor.client.request.HttpRequestData
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir
import java.io.ByteArrayOutputStream
import java.net.InetSocketAddress
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.time.Duration
import java.util.HexFormat
import java.util.concurrent.ConcurrentHashMap

class HttpSourceRepositoryDistributionTest {
    @TempDir
    lateinit var temporary: Path

    @Test
    fun `preserves errors limits and header scope across HTTP requests`() {
        val observed = ConcurrentHashMap<String, String>()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        listOf(401, 403, 404, 429).forEach { status ->
            server.createContext("/$status") { exchange ->
                exchange.use { it.sendResponseHeaders(status, -1) }
            }
        }
        server.createContext("/catalog/index") { exchange ->
            exchange.use {
                observed["origin"] = it.requestHeaders.getFirst("X-Fixture-Token")
                it.responseHeaders.set("Location", "/outside/index")
                it.sendResponseHeaders(302, -1)
            }
        }
        server.createContext("/outside/index") { exchange ->
            exchange.use {
                observed["outside"] = it.requestHeaders.getFirst("X-Fixture-Token") ?: ""
                val content = INDEX.toByteArray()
                it.sendResponseHeaders(200, 0)
                it.responseBody.write(content)
            }
        }
        server.createContext("/bad") { exchange ->
            exchange.use {
                it.sendResponseHeaders(200, 1)
                it.responseBody.write('x'.code)
            }
        }
        server.createContext("/timeout") { exchange ->
            exchange.use {
                Thread.sleep(250)
                it.sendResponseHeaders(200, -1)
            }
        }
        server.start()
        try {
            val base = "http://127.0.0.1:${server.address.port}"
            val client = HttpSourceRepositoryDistribution(allowLocalHttp = true)
            val headers = listOf(RepositoryHeader("X-Fixture-Token", "test-value"))
            assertEquals("Fixture", client.index("$base/catalog/index", headers).catalog.name)
            assertEquals("test-value", observed["origin"])
            assertEquals("", observed["outside"])
            for (status in listOf(401, 403, 404, 429)) {
                val failure = assertThrows<DistributionFailure> { client.index("$base/$status", headers) }
                assertEquals("HTTP_ERROR", failure.code)
                assertEquals(status, failure.httpStatus)
                assertFalse(failure.message.orEmpty().contains("test-value"))
            }
            assertEquals("INVALID_SOURCE_INDEX", failure { client.index("$base/bad", headers) })
            assertEquals("INVALID_ARGUMENT", failure { client.validateHeaders(headers + RepositoryHeader("Host", "test")) })
            val limited = HttpSourceRepositoryDistribution(allowLocalHttp = true, maxIndexBytes = 2)
            assertEquals("INVALID_RESPONSE", failure { limited.index("$base/outside/index", emptyList()) })
            val timed = HttpSourceRepositoryDistribution(allowLocalHttp = true, timeout = Duration.ofMillis(50))
            assertEquals("CANCELLED", failure { timed.index("$base/timeout", emptyList()) })
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun `Contents uses raw responses and compares repository names on redirects`() {
        val requests = mutableListOf<HttpRequestData>()
        val transport =
            FixtureEngine { request ->
                requests.add(request)
                if (requests.size == 1) {
                    FixtureResponse(302, mapOf("Location" to "/repos/owner/other/contents/index.json"))
                } else {
                    FixtureResponse(200, body = INDEX.toByteArray())
                }
            }
        val client = HttpSourceRepositoryDistribution(engine = transport)
        client.index("https://api.github.com/repos/owner/project/contents/index.json", listOf(RepositoryHeader("Authorization", "fixture")))
        assertEquals(2, requests.size)
        assertEquals("https://api.github.com/repos/owner/other/contents/index.json", requests.last().url.toString())
        assertEquals("application/vnd.github.raw+json", requests.first().headers["Accept"])
        assertEquals("fixture", requests.first().headers["Authorization"])
        assertNull(requests.last().headers["Authorization"])
    }

    @Test
    fun `file index needs an explicit root and rejects outside paths and non-files`() {
        val root = Files.createDirectory(temporary.resolve("allowed"))
        val index = Files.writeString(root.resolve("fixture index.json"), INDEX)
        val other = Files.writeString(temporary.resolve("outside.json"), INDEX)
        val subdirectory = Files.createDirectory(root.resolve("directory"))
        val client = HttpSourceRepositoryDistribution(localIndexRoot = root)
        val url = index.toUri().toString()
        assertTrue(
            client
                .index(url, emptyList())
                .catalog.sources
                .isEmpty(),
        )
        assertEquals("INVALID_ARGUMENT", failure { HttpSourceRepositoryDistribution().index(url, emptyList()) })
        assertEquals("INVALID_ARGUMENT", failure { client.index(other.toUri().toString(), emptyList()) })
        assertEquals("INVALID_ARGUMENT", failure { client.index(subdirectory.toUri().toString(), emptyList()) })
        assertEquals("INVALID_ARGUMENT", failure { client.index("file://server/share/index.json", emptyList()) })
        val link = root.resolve("link")
        if (System.getProperty("os.name").startsWith("Windows")) {
            val junction = ProcessBuilder("cmd", "/d", "/c", "mklink", "/J", link.toString(), temporary.toString()).start()
            assertEquals(0, junction.waitFor())
        } else {
            Files.createSymbolicLink(link, temporary)
        }
        try {
            assertEquals("INVALID_ARGUMENT", failure { client.index(link.resolve(other.fileName).toUri().toString(), emptyList()) })
        } finally {
            Files.delete(link)
        }

        Thread.currentThread().interrupt()
        try {
            assertEquals("CANCELLED", failure { client.index(url, emptyList()) })
        } finally {
            Thread.interrupted()
        }
    }

    @Test
    fun `streams authenticated package and verifies size and digest`() {
        val archive = ByteArray(180_000) { (it % 253).toByte() }
        val hash = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(archive))
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/catalog/") { exchange ->
            exchange.use {
                if (it.requestHeaders.getFirst("X-Fixture-Token") != "test-value") {
                    it.sendResponseHeaders(401, -1)
                } else {
                    val content = if (it.requestURI.path.endsWith("truncated")) archive.copyOf(1024) else archive
                    it.sendResponseHeaders(200, 0)
                    it.responseBody.write(content)
                }
            }
        }
        server.start()
        try {
            val base = "http://127.0.0.1:${server.address.port}/catalog"
            val client = HttpSourceRepositoryDistribution(allowLocalHttp = true)
            val headers = listOf(RepositoryHeader("X-Fixture-Token", "test-value"))

            fun download(
                name: String,
                bytes: Long,
                sha256: String,
                cancelled: () -> Boolean = { false },
            ): ByteArray {
                val output = ByteArrayOutputStream()
                client.downloadPackage("$base/$name", "$base/index.json", headers, bytes, sha256, output, cancelled = cancelled)
                return output.toByteArray()
            }
            assertTrue(archive.contentEquals(download("archive", archive.size.toLong(), hash)))
            assertEquals("INVALID_SOURCE_PACKAGE", failure { download("archive", 32L * 1024 * 1024 + 1, hash) })
            assertEquals("INVALID_SOURCE_PACKAGE", failure { download("truncated", archive.size.toLong(), hash) })
            assertEquals("INVALID_SOURCE_PACKAGE", failure { download("archive", archive.size.toLong(), "0".repeat(64)) })
            assertEquals("CANCELLED", failure { download("archive", archive.size.toLong(), hash) { true } })
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun `retries once a connection the server closed before answering but never a timeout`() {
        val archive = ByteArray(4096) { (it % 7).toByte() }
        val hash = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(archive))
        run {
            val base = "http://127.0.0.1:8080/catalog"
            var calls = 0
            var failures = 0
            var failure: () -> java.io.IOException = { java.io.IOException("unexpected end of stream") }
            val transport =
                FixtureEngine {
                    calls++
                    if (failures > 0) {
                        failures--
                        throw failure()
                    }
                    FixtureResponse(200, body = archive)
                }
            val client = HttpSourceRepositoryDistribution(allowLocalHttp = true, engine = transport)

            fun download() =
                ByteArrayOutputStream().also {
                    client.downloadPackage("$base/archive", "$base/index.json", emptyList(), archive.size.toLong(), hash, it)
                }

            failures = 1
            assertTrue(archive.contentEquals(download().toByteArray()))
            assertEquals(2, calls)
            calls = 0
            failures = 2
            assertEquals("HTTP_ERROR", failure { download() })
            assertEquals(2, calls)
            calls = 0
            failures = 1
            failure = { java.net.SocketTimeoutException("read timed out") }
            assertEquals("CANCELLED", failure { download() })
            assertEquals(1, calls)
        }
    }

    private fun failure(action: () -> Unit): String = assertThrows<DistributionFailure>(action).code

    private companion object {
        const val INDEX = """{"indexVersion":1,"name":"Fixture","sources":[]}"""
    }
}
