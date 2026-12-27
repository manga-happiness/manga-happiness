package app.mangahappiness.server.http

import app.mangahappiness.server.testing.TestJson
import app.mangahappiness.server.testing.TestServer
import app.mangahappiness.server.testing.TestSessions
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import org.junit.jupiter.api.io.TempDir
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.Socket
import java.net.URI
import java.net.URLEncoder
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.charset.StandardCharsets
import java.nio.file.Path
import java.time.Duration

/**
 * JSON bodies are read up to [JSON_BODY_LIMIT], on public routes too: a larger declared length is
 * refused before the body is read, and a body without one stops being read past the limit. File
 * uploads keep their own limits.
 */
@Timeout(120)
class JsonBodyLimitTest {
    @TempDir lateinit var directory: Path

    private val http = HttpClient.newHttpClient()

    @Test
    fun `sign-in and setup refuse a body over the limit without reading it`() {
        TestServer.start(directory).use { server ->
            for (path in listOf("/api/setup", "/api/auth/login")) {
                // 100 MB declared, a few bytes sent: the answer comes without waiting for the rest.
                val declared = raw(server, path, "Content-Length: 104857600") { it.write("""{"username":"""".toByteArray()) }
                assertTooLarge(declared, path)
                val streamed =
                    raw(server, path, "Transfer-Encoding: chunked") { output ->
                        val chunk = ByteArray(CHUNK) { 'a'.code.toByte() }
                        repeat(((JSON_BODY_LIMIT + 4 * CHUNK) / CHUNK).toInt()) {
                            output.write("${CHUNK.toString(16)}\r\n".toByteArray())
                            output.write(chunk)
                            output.write("\r\n".toByteArray())
                        }
                        output.write("0\r\n\r\n".toByteArray())
                    }
                assertTooLarge(streamed, path)
            }
            // Refused bodies changed nothing: the setup is still open and works with an ordinary body.
            assertEquals(200, post(server, "/api/setup", CREDENTIALS, chunked = false).statusCode())
        }
    }

    @Test
    fun `a body of exactly the limit is read, declared or streamed`() {
        TestServer.start(directory).use { server ->
            TestSessions.cookie(server)
            // JSON allows trailing whitespace, so the padded credentials still sign in.
            val padded = CREDENTIALS + " ".repeat(JSON_BODY_LIMIT.toInt() - CREDENTIALS.length)
            assertEquals(JSON_BODY_LIMIT.toInt(), padded.toByteArray().size)
            for (chunked in listOf(false, true)) {
                val response = post(server, "/api/auth/login", padded, chunked)
                assertEquals(200, response.statusCode(), response.body())
            }
            val over = raw(server, "/api/auth/login", "Content-Length: ${JSON_BODY_LIMIT + 1}") { it.write((padded + " ").toByteArray()) }
            assertTooLarge(over, "/api/auth/login")
        }
    }

    @Test
    fun `a chapter import upload keeps its own limit`() {
        TestServer.start(directory).use { server ->
            val cookie = TestSessions.cookie(server)
            val created =
                http.send(
                    HttpRequest
                        .newBuilder(URI("${server.base}/api/imports/chapters"))
                        .header("Cookie", cookie)
                        .POST(HttpRequest.BodyPublishers.noBody())
                        .build(),
                    HttpResponse.BodyHandlers.ofString(),
                )
            assertEquals(201, created.statusCode(), created.body())
            val session = TestJson.readTree(created.body()).path("id").asString()
            val bytes = ByteArray(3 * JSON_BODY_LIMIT.toInt()) { (it % 251).toByte() }
            for (chunked in listOf(false, true)) {
                val publisher =
                    if (chunked) {
                        HttpRequest.BodyPublishers.ofInputStream { bytes.inputStream() }
                    } else {
                        HttpRequest.BodyPublishers
                            .ofByteArray(
                                bytes,
                            )
                    }
                val uploaded =
                    http.send(
                        HttpRequest
                            .newBuilder(URI("${server.base}/api/imports/chapters/$session/files"))
                            .timeout(Duration.ofSeconds(60))
                            .header("Cookie", cookie)
                            .header("Content-Type", "application/octet-stream")
                            .header("X-Import-Path", URLEncoder.encode("big-$chunked.cbz", StandardCharsets.UTF_8))
                            .PUT(publisher)
                            .build(),
                        HttpResponse.BodyHandlers.ofString(),
                    )
                assertEquals(200, uploaded.statusCode(), uploaded.body())
                assertEquals(bytes.size.toLong(), TestJson.readTree(uploaded.body()).path("bytes").asLong())
            }
        }
    }

    private fun assertTooLarge(
        response: RawResponse,
        path: String,
    ) {
        assertEquals(413, response.status, "$path: ${response.body}")
        assertEquals("PAYLOAD_TOO_LARGE", TestJson.readTree(response.body).path("code").asString(), path)
        assertEquals("no-store", response.headers["cache-control"], path)
    }

    private fun post(
        server: TestServer,
        path: String,
        body: String,
        chunked: Boolean,
    ): HttpResponse<String> {
        val bytes = body.toByteArray()
        val publisher =
            if (chunked) HttpRequest.BodyPublishers.ofInputStream { bytes.inputStream() } else HttpRequest.BodyPublishers.ofByteArray(bytes)
        return http.send(
            HttpRequest
                .newBuilder(URI(server.base + path))
                .timeout(Duration.ofSeconds(30))
                .header("Content-Type", "application/json")
                .POST(publisher)
                .build(),
            HttpResponse.BodyHandlers.ofString(),
        )
    }

    /**
     * Sends a JSON `POST` to [path] over a plain socket with [framing] as its length header, writing
     * the body with [body] on another thread, and reads the answer without waiting for that thread:
     * the server answers before the body ends, and may stop reading it.
     */
    private fun raw(
        server: TestServer,
        path: String,
        framing: String,
        body: (OutputStream) -> Unit,
    ): RawResponse =
        Socket("127.0.0.1", server.port).use { socket ->
            socket.soTimeout = 30_000
            val output = socket.getOutputStream()
            val head = "POST $path HTTP/1.1\r\nHost: 127.0.0.1:${server.port}\r\nContent-Type: application/json\r\n$framing\r\n\r\n"
            output.write(head.toByteArray(StandardCharsets.ISO_8859_1))
            output.flush()
            val writer =
                Thread {
                    runCatching {
                        body(output)
                        output.flush()
                    }
                }.apply {
                    isDaemon = true
                    start()
                }
            try {
                read(socket.getInputStream())
            } finally {
                writer.interrupt()
            }
        }

    private fun read(input: InputStream): RawResponse {
        val head = ByteArrayOutputStream()
        while (!head.toString(StandardCharsets.ISO_8859_1).endsWith("\r\n\r\n")) {
            val next = input.read()
            check(next >= 0) { "The connection closed before the answer's headers" }
            head.write(next)
        }
        val lines = head.toString(StandardCharsets.ISO_8859_1).trimEnd().split("\r\n")
        val headers = lines.drop(1).associate { it.substringBefore(':').trim().lowercase() to it.substringAfter(':').trim() }
        val length = checkNotNull(headers["content-length"]?.toInt()) { "The answer has no Content-Length" }
        return RawResponse(lines.first().split(' ')[1].toInt(), headers, String(input.readNBytes(length), StandardCharsets.UTF_8))
    }

    private class RawResponse(
        val status: Int,
        val headers: Map<String, String>,
        val body: String,
    )

    private companion object {
        const val CHUNK = 64 * 1024
        val CREDENTIALS = """{"username":"${TestSessions.ADMIN}","password":"${TestSessions.PASSWORD}"}"""
    }
}
