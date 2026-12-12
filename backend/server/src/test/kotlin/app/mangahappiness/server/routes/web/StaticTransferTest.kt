package app.mangahappiness.server.routes.web

import app.mangahappiness.server.testing.TestServer
import io.ktor.server.application.createApplicationPlugin
import io.ktor.server.application.install
import io.ktor.server.request.path
import kotlinx.coroutines.job
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.api.parallel.ResourceLock
import org.junit.jupiter.api.parallel.Resources
import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.io.PrintStream
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.file.Files
import java.nio.file.Path
import java.security.DigestInputStream
import java.security.MessageDigest
import java.time.Duration
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.random.Random

@Timeout(60)
class StaticTransferTest {
    @TempDir
    lateinit var directory: Path

    @Test
    fun `transmits the complete file to twenty concurrent clients`() {
        val file = bundle("large-X.js")
        val expected = Files.newInputStream(file).use { digest(it) }
        val length = Files.size(file)
        TestServer.start(directory).use { server ->
            HttpClient.newHttpClient().use { client ->
                Executors.newVirtualThreadPerTaskExecutor().use { executor ->
                    val ready = CountDownLatch(20)
                    val request = HttpRequest.newBuilder(URI(server.base + "/large-X.js")).timeout(Duration.ofSeconds(20)).build()
                    val transfers =
                        List(20) {
                            executor.submit {
                                ready.countDown()
                                assertTrue(ready.await(10, TimeUnit.SECONDS))
                                val response = client.send(request, HttpResponse.BodyHandlers.ofInputStream())
                                response.body().use { stream ->
                                    assertEquals(200, response.statusCode())
                                    assertEquals(length, response.headers().firstValueAsLong("Content-Length").orElseThrow())
                                    val actual = digest(stream)
                                    assertEquals(length, actual.first)
                                    assertArrayEquals(expected.second, actual.second)
                                }
                            }
                        }
                    transfers.forEach { it.get(30, TimeUnit.SECONDS) }
                }
            }
        }
    }

    @Test
    @ResourceLock(Resources.SYSTEM_OUT)
    fun `ends an abandoned transfer without logging an error`() {
        bundle("abandoned-X.js")
        val ended = CountDownLatch(1)
        val logs = ByteArrayOutputStream()
        val previous = System.out
        TestServer.start(directory).use { server ->
            server.application.install(
                createApplicationPlugin("ObserveStaticTransfer") {
                    onCall { call ->
                        if (call.request.path() == "/abandoned-X.js") {
                            call.coroutineContext.job.invokeOnCompletion { ended.countDown() }
                        }
                    }
                },
            )
            PrintStream(logs, true, Charsets.UTF_8).use { captured ->
                System.setOut(captured)
                try {
                    Socket().use { socket ->
                        socket.receiveBufferSize = 4096
                        socket.soTimeout = 5000
                        socket.setSoLinger(true, 0)
                        socket.connect(InetSocketAddress("127.0.0.1", server.port), 5000)
                        socket.getOutputStream().write(
                            "GET /abandoned-X.js HTTP/1.1\r\nHost: 127.0.0.1\r\nConnection: close\r\n\r\n".encodeToByteArray(),
                        )
                        val part = socket.getInputStream().readNBytes(8192)
                        assertEquals(8192, part.size)
                        assertTrue(part.copyOf(12).decodeToString().startsWith("HTTP/1.1 200"))
                        assertEquals(1L, ended.count, "the client must close while the transfer is in progress")
                    }
                    assertTrue(ended.await(10, TimeUnit.SECONDS), "disconnect must end the response")
                } finally {
                    System.setOut(previous)
                }
            }
        }
        val output = logs.toString(Charsets.UTF_8)
        assertTrue(output.isEmpty(), output)
    }

    private fun bundle(name: String): Path {
        val file = Files.createDirectories(directory.resolve("static")).resolve(name)
        val random = Random(42)
        Files.newOutputStream(file).buffered().use { output ->
            val buffer = ByteArray(64 * 1024)
            repeat(128) { output.write(random.nextBytes(buffer)) }
        }
        return file
    }

    private fun digest(input: java.io.InputStream): Pair<Long, ByteArray> {
        val sha256 = MessageDigest.getInstance("SHA-256")
        val length = DigestInputStream(input, sha256).transferTo(OutputStream.nullOutputStream())
        return length to sha256.digest()
    }
}
