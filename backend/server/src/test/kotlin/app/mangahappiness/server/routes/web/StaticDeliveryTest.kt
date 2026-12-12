package app.mangahappiness.server.routes.web

import app.mangahappiness.server.http.CacheControls
import app.mangahappiness.server.testing.TestServer
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import org.junit.jupiter.api.io.TempDir
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.file.Files
import java.nio.file.Path
import java.time.Duration
import java.util.Base64
import java.util.zip.GZIPOutputStream

@Timeout(60)
class StaticDeliveryTest {
    @TempDir
    lateinit var directory: Path

    @Test
    fun `serves the SPA and classifies cache by original file location`() =
        withBrowser { browser, base, client ->
            val index = Files.writeString(browser.resolve("index.html"), "<title>SPA</title>")
            val gzipIndex = gzip(Files.readAllBytes(index))
            Files.write(browser.resolve("index.html.gz"), gzipIndex)
            Files.writeString(browser.resolve("main-X.js"), "console.log(42);")
            Files.write(browser.resolve("media").createDirectory().resolve("a.woff2"), byteArrayOf(0, 1))
            val noVnc = Files.createDirectories(browser.resolve("third-party/novnc/core"))
            Files.writeString(noVnc.resolve("rfb.js"), "export {};")

            val root = client.get(base, "/")
            assertEquals(200, root.statusCode())
            assertArrayEquals(Files.readAllBytes(index), root.body())
            assertEquals("text/html", root.header("Content-Type"))
            assertEquals(CacheControls.NO_CACHE, root.header("Cache-Control"))
            assertEquals("Accept-Encoding", root.header("Vary"))
            val tag = root.header("ETag") ?: error("Missing index ETag")
            for (path in listOf("/index.html", "/server-library")) {
                val page = client.get(base, path)
                assertEquals(200, page.statusCode(), path)
                assertArrayEquals(root.body(), page.body(), path)
                for (header in listOf("Content-Type", "Content-Length", "Cache-Control", "ETag", "Vary")) {
                    assertEquals(root.header(header), page.header(header), "$path $header")
                }
            }
            val identity = client.get(base, "/index.html", "br;q=0, gzip;q=0")
            assertNull(identity.header("Content-Encoding"))
            assertEquals("Accept-Encoding", identity.header("Vary"))
            assertArrayEquals(root.body(), identity.body())
            val compressedPage = client.get(base, "/server-library", "gzip")
            assertEquals("gzip", compressedPage.header("Content-Encoding"))
            assertEquals(CacheControls.NO_CACHE, compressedPage.header("Cache-Control"))
            assertArrayEquals(gzipIndex, compressedPage.body())
            assertEquals(CacheControls.IMMUTABLE, client.get(base, "/main-X.js").header("Cache-Control"))
            assertEquals(CacheControls.IMMUTABLE, client.get(base, "/media/a.woff2").header("Cache-Control"))
            val copied = client.get(base, "/third-party/novnc/core/rfb.js", "br, gzip")
            assertEquals(200, copied.statusCode())
            assertEquals(CacheControls.NO_CACHE, copied.header("Cache-Control"))
            assertNull(copied.header("Vary"))
            assertNull(copied.header("Content-Encoding"))

            val cached = client.get(base, "/", tag = "\"unrelated\", W/$tag")
            assertEquals(304, cached.statusCode())
            assertEquals(tag, cached.header("ETag"))
            assertEquals(CacheControls.NO_CACHE, cached.header("Cache-Control"))
            assertNull(cached.header("Content-Type"))
            assertNull(cached.header("Content-Length"))
            assertEquals(0, cached.body().size)
            assertEquals(200, client.get(base, "/index.html", tag = copied.header("ETag")).statusCode())

            val updated = "<title>Updated SPA</title>"
            Files.writeString(index, updated)
            val changed = client.get(base, "/", tag = tag)
            assertEquals(200, changed.statusCode())
            assertEquals(updated, changed.body().decodeToString())
            assertNotEquals(tag, changed.header("ETag"))
        }

    @Test
    fun `under a prefix the index carries it without compressed variants while bundles keep theirs`() {
        // The real path, as in TestServer: never a Windows short (8.3) name.
        val browser = directory.resolve("browser").createDirectory().toRealPath()
        val built = "<!doctype html><base href=\"/\"><title>SPA</title>"
        Files.writeString(browser.resolve("index.html"), built)
        Files.write(browser.resolve("index.html.gz"), gzip(built.encodeToByteArray()))
        val javascript = "console.log(42);".encodeToByteArray()
        val brotli = Base64.getDecoder().decode("iweAY29uc29sZS5sb2coNDIpOwM=")
        Files.write(browser.resolve("main-X.js"), javascript)
        Files.write(browser.resolve("main-X.js.br"), brotli)
        val properties = mapOf("manga.static-directory" to browser.toString(), "manga.base-path" to "/exemplo")
        TestServer.start(directory, properties = properties).use { server ->
            HttpClient.newHttpClient().use { client ->
                val base = server.base
                val expected = "<!doctype html><base href=\"/exemplo/\"><title>SPA</title>"
                val root = client.get(base, "/exemplo/", "gzip, br")
                assertEquals(200, root.statusCode())
                assertEquals(expected, root.body().decodeToString())
                assertNull(root.header("Content-Encoding"))
                assertNull(root.header("Vary"))
                assertEquals("text/html", root.header("Content-Type"))
                assertEquals(CacheControls.NO_CACHE, root.header("Cache-Control"))
                assertEquals(expected.length.toString(), root.header("Content-Length"))
                val tag = root.header("ETag") ?: error("Missing index ETag")
                for (path in listOf("/exemplo/index.html", "/exemplo/server-library", "/exemplo/read/s/m/c")) {
                    val page = client.get(base, path, "gzip, br")
                    assertEquals(200, page.statusCode(), path)
                    assertEquals(expected, page.body().decodeToString(), path)
                    assertEquals(tag, page.header("ETag"), path)
                    assertNull(page.header("Content-Encoding"), path)
                }
                val cached = client.get(base, "/exemplo/server-library", tag = tag)
                assertEquals(304, cached.statusCode())
                assertEquals(tag, cached.header("ETag"))

                val bundle = client.get(base, "/exemplo/main-X.js", "gzip, deflate, br")
                assertEquals("br", bundle.header("Content-Encoding"))
                assertEquals("Accept-Encoding", bundle.header("Vary"))
                assertArrayEquals(brotli, bundle.body())
                assertEquals(404, client.get(base, "/main-X.js").statusCode())

                Files.writeString(browser.resolve("index.html"), "<!doctype html><base href=\"/\"><title>New</title>")
                val changed = client.get(base, "/exemplo/", tag = tag)
                assertEquals(200, changed.statusCode())
                assertEquals("<!doctype html><base href=\"/exemplo/\"><title>New</title>", changed.body().decodeToString())
                assertNotEquals(tag, changed.header("ETag"))
            }
        }
    }

    @Test
    fun `negotiates existing representations with their length and conditional headers`() =
        withBrowser { browser, base, client ->
            val javascript = "console.log(42);".encodeToByteArray()
            val brotli = Base64.getDecoder().decode("iweAY29uc29sZS5sb2coNDIpOwM=")
            val stylesheet = "html { color: black; }".encodeToByteArray()
            val gzip = gzip(stylesheet)
            Files.write(browser.resolve("main-X.js"), javascript)
            Files.write(browser.resolve("main-X.js.br"), brotli)
            Files.write(browser.resolve("main-X.js.gz"), gzip(javascript))
            Files.write(browser.resolve("styles-X.css"), stylesheet)
            Files.write(browser.resolve("styles-X.css.gz"), gzip)

            val compressed = client.get(base, "/main-X.js", "gzip, deflate, br")
            assertEquals(200, compressed.statusCode())
            assertEquals("br", compressed.header("Content-Encoding"))
            assertEquals("text/javascript", compressed.header("Content-Type"))
            assertEquals(brotli.size.toString(), compressed.header("Content-Length"))
            assertEquals("Accept-Encoding", compressed.header("Vary"))
            assertArrayEquals(brotli, compressed.body())
            val compressedTag = compressed.header("ETag") ?: error("Missing Brotli ETag")
            val revalidated = client.get(base, "/main-X.js", "br", compressedTag)
            assertEquals(304, revalidated.statusCode())
            assertEquals(0, revalidated.body().size)
            for (header in listOf("ETag", "Vary", "Cache-Control")) {
                assertEquals(compressed.header(header), revalidated.header(header), header)
            }
            assertNull(revalidated.header("Content-Type"))
            assertEquals(304, client.get(base, "/main-X.js", "br", "*").statusCode())

            for (encoding in listOf(null, "br;q=0, gzip;q=0")) {
                val identity = client.get(base, "/main-X.js", encoding, compressedTag)
                assertEquals(200, identity.statusCode())
                assertEquals("Accept-Encoding", identity.header("Vary"))
                assertNull(identity.header("Content-Encoding"))
                assertNotEquals(compressedTag, identity.header("ETag"))
                assertArrayEquals(javascript, identity.body())
            }

            val css = client.get(base, "/styles-X.css", "gzip")
            assertEquals(200, css.statusCode())
            assertEquals("gzip", css.header("Content-Encoding"))
            assertEquals("text/css", css.header("Content-Type"))
            assertEquals(gzip.size.toString(), css.header("Content-Length"))
            assertArrayEquals(gzip, css.body())
            assertEquals(404, client.get(base, "/main-X.js.br").statusCode())
            assertEquals(404, client.get(base, "/main-X.js.gz").statusCode())
        }

    @Test
    fun `rejects traversal and missing assets`() =
        withBrowser { browser, base, client ->
            val foreignContent = "outside frontend fixture"
            Files.writeString(directory.resolve("private.js"), foreignContent)
            browser.resolve("media").createDirectory()
            for (path in listOf("/..%2Fprivate.js", "/media/../../private.js", "/media//private.js", "/%5Cprivate.js", "/missing%3F.js")) {
                val rejected = client.get(base, path)
                assertEquals(404, rejected.statusCode(), path)
                assertFalse(rejected.body().decodeToString().contains(foreignContent), path)
            }
        }

    @Test
    fun `rejects a link to a file outside the frontend directory`() =
        withBrowser { browser, base, client ->
            val foreignContent = "outside frontend fixture"
            val foreign = Files.writeString(directory.resolve("private.js"), foreignContent)
            try {
                Files.createSymbolicLink(browser.resolve("evil.js"), foreign)
            } catch (error: IOException) {
                assumeTrue(false, "Symbolic link creation is unavailable: ${error.javaClass.simpleName}")
            }
            val rejected = client.get(base, "/evil.js")
            assertEquals(404, rejected.statusCode())
            assertFalse(rejected.body().decodeToString().contains(foreignContent))
        }

    private fun withBrowser(block: (Path, String, HttpClient) -> Unit) {
        // The real path, as in TestServer: never a Windows short (8.3) name.
        val browser = directory.resolve("browser").createDirectory().toRealPath()
        TestServer.start(directory, properties = mapOf("manga.static-directory" to browser.toString())).use { server ->
            HttpClient.newHttpClient().use { client -> block(browser, server.base, client) }
        }
    }

    private fun Path.createDirectory(): Path = Files.createDirectory(this)

    private fun HttpClient.get(
        base: String,
        path: String,
        encoding: String? = null,
        tag: String? = null,
    ): HttpResponse<ByteArray> {
        val request = HttpRequest.newBuilder(URI(base + path)).timeout(Duration.ofSeconds(10))
        encoding?.let { request.header("Accept-Encoding", it) }
        tag?.let { request.header("If-None-Match", it) }
        return send(request.build(), HttpResponse.BodyHandlers.ofByteArray())
    }

    private fun HttpResponse<*>.header(name: String): String? = headers().firstValue(name).orElse(null)

    private fun gzip(bytes: ByteArray): ByteArray =
        ByteArrayOutputStream().also { output -> GZIPOutputStream(output).use { it.write(bytes) } }.toByteArray()
}
