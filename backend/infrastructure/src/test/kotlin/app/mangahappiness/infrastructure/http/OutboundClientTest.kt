package app.mangahappiness.infrastructure.http

import app.mangahappiness.application.models.OutboundNetworkRoute
import app.mangahappiness.application.models.ProxyCredentials
import app.mangahappiness.domain.models.proxies.NetworkRoute
import app.mangahappiness.domain.models.proxies.ProxyEndpoint
import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsText
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URI
import java.net.http.HttpClient
import java.nio.file.Files
import java.nio.file.Path
import java.security.KeyStore
import java.util.Base64
import java.util.concurrent.atomic.AtomicReference
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManagerFactory
import kotlin.concurrent.thread

class OutboundClientTest {
    @org.junit.jupiter.api.io.TempDir
    lateinit var directory: Path

    @Test
    fun `CONNECT authenticates to the proxy and sends neither auth header into the tunnel`() {
        val tls = localTls()
        val address = InetAddress.getByName("127.0.0.1")
        val target = tls.serverSocketFactory.createServerSocket(0, 1, address)
        target.use {
            ServerSocket(0, 2, address).use { proxy ->
                proxy.soTimeout = 5_000
                target.soTimeout = 5_000
                val authorization = Base64.getEncoder().encodeToString("proxy-user:proxy-password".toByteArray())
                val received = AtomicReference<List<String>>()
                val toTarget =
                    thread(isDaemon = true) {
                        target.accept().use { origin ->
                            received.set(origin.headers())
                            origin.reply("200 OK", "tunneled")
                        }
                    }
                val connect =
                    thread(isDaemon = true) {
                        proxy.accept().use { first ->
                            first.headers()
                            first.reply("407 Proxy Authentication Required", extra = "Proxy-Authenticate: Basic realm=\"unit\"\r\n")
                        }
                        proxy.accept().use { tunnel ->
                            val request = tunnel.headers()
                            check(request.first().startsWith("CONNECT localhost:${target.localPort} "))
                            check(request.any { it.equals("Proxy-Authorization: Basic $authorization", ignoreCase = true) })
                            Socket(address, target.localPort).use { origin ->
                                tunnel.getOutputStream().write("HTTP/1.1 200 Connection Established\r\n\r\n".toByteArray())
                                val upstream =
                                    thread(isDaemon = true) { runCatching { tunnel.getInputStream().copyTo(origin.getOutputStream()) } }
                                runCatching { origin.getInputStream().copyTo(tunnel.getOutputStream()) }
                                upstream.join(1000)
                            }
                        }
                    }
                OutboundClient({ route(proxy) }, configureJava = {
                    config {
                        sslContext(tls)
                        version(HttpClient.Version.HTTP_1_1)
                    }
                }) {}.use { client ->
                    runBlocking {
                        withTimeout(10_000) {
                            assertEquals("tunneled", client.execute { it.get("https://localhost:${target.localPort}/").bodyAsText() })
                        }
                    }
                }
                connect.join(1000)
                toTarget.join(1000)
                val headers = checkNotNull(received.get())
                assertEquals("GET / HTTP/1.1", headers.first())
                check(headers.none { it.substringBefore(':').endsWith("authorization", ignoreCase = true) })
            }
        }
    }

    @Test
    fun `changing the route interrupts a live request and uses the new proxy next`() =
        runBlocking {
            withTimeout(10_000) {
                val received = CompletableDeferred<String>()
                ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { first ->
                    ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { second ->
                        val selected = AtomicReference(route(first))
                        val firstThread =
                            thread(isDaemon = true) {
                                first.accept().use { socket ->
                                    received.complete(socket.request())
                                    try {
                                        while (socket.getInputStream().read() != -1) {
                                            // Keep the call open until its route is retired.
                                        }
                                    } catch (_: IOException) {
                                        // Engine shutdown may reset the socket.
                                    }
                                }
                            }
                        val secondThread =
                            thread(isDaemon = true) {
                                second.accept().use { socket ->
                                    socket.request()
                                    socket.getOutputStream().write(
                                        "HTTP/1.1 200 OK\r\nContent-Length: 3\r\nConnection: close\r\n\r\nnew".toByteArray(),
                                    )
                                }
                            }
                        try {
                            OutboundClient(selected::get) { followRedirects = false }.use { client ->
                                val pending =
                                    async {
                                        runCatching {
                                            client.execute { it.get("http://destination.invalid/").bodyAsText() }
                                        }
                                    }
                                assertEquals("GET http://destination.invalid/ HTTP/1.1", received.await())
                                selected.set(route(second))
                                client.refresh()
                                val interrupted = pending.await().exceptionOrNull()
                                check(interrupted is IOException)
                                assertEquals("OUTBOUND_ROUTE_CHANGED", interrupted.message)
                                assertEquals("new", client.execute { it.get("http://destination.invalid/").bodyAsText() })
                            }
                        } finally {
                            firstThread.join(1000)
                            secondThread.join(1000)
                        }
                    }
                }
            }
        }

    private fun route(server: ServerSocket) =
        OutboundNetworkRoute(
            NetworkRoute.Via(server.localPort.toString(), ProxyEndpoint(server.inetAddress.hostAddress, server.localPort)),
            ProxyCredentials("proxy-user", "proxy-password"),
        )

    private fun Socket.request(): String = headers().first()

    private fun Socket.headers(): List<String> {
        soTimeout = 5_000
        val input = getInputStream()
        return buildList {
            while (true) {
                val line = StringBuilder()
                while (true) {
                    val byte = input.read()
                    if (byte == -1 || byte == 10) break
                    if (byte != 13) line.append(byte.toChar())
                }
                if (line.isEmpty()) break
                add(line.toString())
            }
        }
    }

    private fun Socket.reply(
        status: String,
        body: String = "",
        extra: String = "",
    ) {
        getOutputStream().write(
            "HTTP/1.1 $status\r\nContent-Length: ${body.length}\r\nConnection: close\r\n$extra\r\n$body".toByteArray(),
        )
    }

    private fun localTls(): SSLContext {
        val keytool = Path.of(System.getProperty("java.home"), "bin", "keytool")
        val path = directory.resolve("origin.p12")
        val password = "local-fixture-password"
        val process =
            ProcessBuilder(
                keytool.toString(),
                "-genkeypair",
                "-alias",
                "origin",
                "-keyalg",
                "EC",
                "-dname",
                "CN=localhost",
                "-ext",
                "SAN=dns:localhost",
                "-storetype",
                "PKCS12",
                "-keystore",
                path.toString(),
                "-storepass",
                password,
            ).redirectErrorStream(true).start()
        val output = process.inputStream.bufferedReader().use { it.readText() }
        check(process.waitFor() == 0) { output }
        val store = KeyStore.getInstance("PKCS12").apply { Files.newInputStream(path).use { load(it, password.toCharArray()) } }
        val keyManager =
            KeyManagerFactory
                .getInstance(
                    KeyManagerFactory.getDefaultAlgorithm(),
                ).apply { init(store, password.toCharArray()) }
        val trustManager = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply { init(store) }
        return SSLContext.getInstance("TLS").apply { init(keyManager.keyManagers, trustManager.trustManagers, null) }
    }
}
