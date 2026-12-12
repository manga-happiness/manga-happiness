package app.mangahappiness.server.http

import app.mangahappiness.server.testing.TestServer
import io.ktor.server.cio.CIO
import io.ktor.server.engine.embeddedServer
import io.ktor.server.routing.get
import io.ktor.server.routing.routing
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import org.junit.jupiter.api.io.TempDir
import java.io.InputStream
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.file.Path
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@Timeout(60)
class StreamCancellationTest {
    @TempDir lateinit var directory: Path

    @Test
    fun `a client that leaves a byte stream closes its source`() {
        val closed = CountDownLatch(1)
        // An image or CBZ larger than anything the client reads.
        val endless =
            object : InputStream() {
                override fun read(): Int = 7

                override fun read(
                    buffer: ByteArray,
                    offset: Int,
                    length: Int,
                ): Int {
                    buffer.fill(7, offset, offset + length)
                    return length
                }

                override fun close() = closed.countDown()
            }
        TestServer.start(directory).use { backend ->
            val server =
                embeddedServer(CIO, port = 0, host = "127.0.0.1") {
                    attributes.put(ComponentsKey, backend.components)
                    routing { get("/stream") { call.respondStream("application/octet-stream", null, endless) } }
                }.start(wait = false)
            try {
                val port =
                    runBlocking {
                        server.engine
                            .resolvedConnectors()
                            .first()
                            .port
                    }
                val response =
                    HttpClient.newHttpClient().send(
                        HttpRequest.newBuilder(URI("http://127.0.0.1:$port/stream")).build(),
                        HttpResponse.BodyHandlers.ofInputStream(),
                    )
                assertEquals(200, response.statusCode())
                response.body().use { body -> assertEquals(1024, body.readNBytes(1024).size) }
                assertTrue(closed.await(20, TimeUnit.SECONDS), "leaving the stream must close its source")
            } finally {
                server.stop(0, 0)
            }
        }
    }
}
