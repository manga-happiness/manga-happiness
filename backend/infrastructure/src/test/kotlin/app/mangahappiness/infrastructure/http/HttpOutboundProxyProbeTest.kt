package app.mangahappiness.infrastructure.http

import app.mangahappiness.application.models.OutboundNetworkRoute
import app.mangahappiness.application.models.ProxyCredentials
import app.mangahappiness.application.models.ProxyTestResult
import app.mangahappiness.application.models.ProxyTestStatus
import app.mangahappiness.domain.models.proxies.NetworkRoute
import app.mangahappiness.domain.models.proxies.ProxyEndpoint
import com.sun.net.httpserver.HttpServer
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Test
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.URI
import kotlin.concurrent.thread

class HttpOutboundProxyProbeTest {
    @Test
    fun `tests a draft with HEAD and regards destination redirects as success`() {
        val result = exchange("http", "302 Found")
        assertEquals(ProxyTestStatus.OK, result.first.status)
        assertNotNull(result.first.latencyMs)
        assertEquals("HEAD http://origin.invalid/ HTTP/1.1", result.second)
    }

    @Test
    fun `classifies CONNECT responses and invalid TLS without returning upstream messages`() {
        assertEquals(ProxyTestStatus.PROXY_AUTH_REJECTED, exchange("https", "407 Proxy Authentication Required").first.status)
        assertEquals(ProxyTestStatus.TUNNEL_REFUSED, exchange("https", "403 Forbidden").first.status)
        assertEquals(ProxyTestStatus.TLS_ERROR, exchange("https", "200 Connection Established", tlsAlert = true).first.status)
    }

    @Test
    fun `distinguishes rejected proxy credentials from an origin authentication challenge`() {
        val proxy = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        proxy.createContext("/") { exchange ->
            exchange.use {
                val expectsProxyAuth = it.requestURI.path == "/proxy-auth"
                val challenge = if (expectsProxyAuth) "Proxy-Authenticate" else "WWW-Authenticate"
                it.responseHeaders.set(challenge, "Basic realm=\"fixture\"")
                it.sendResponseHeaders(if (expectsProxyAuth) 407 else 401, -1)
            }
        }
        proxy.start()
        try {
            val route = route(proxy.address.port).copy(credentials = ProxyCredentials("user", "wrong-password"))
            assertEquals(
                ProxyTestStatus.PROXY_AUTH_REJECTED,
                HttpOutboundProxyProbe(URI("http://origin.invalid/proxy-auth")).test(route).status,
            )
            assertEquals(
                ProxyTestStatus.OK,
                HttpOutboundProxyProbe(URI("http://origin.invalid/origin-auth")).test(route).status,
            )
        } finally {
            proxy.stop(0)
        }
    }

    @Test
    fun `classifies a proxy that cannot be reached or does not respond`() {
        assertEquals(ProxyTestStatus.TIMEOUT, exchange("http", null).first.status)
        val unavailable = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { it.localPort }
        assertEquals(ProxyTestStatus.PROXY_UNREACHABLE, probe("http").test(route(unavailable)).status)
    }

    private fun exchange(
        scheme: String,
        status: String?,
        tlsAlert: Boolean = false,
    ): Pair<ProxyTestResult, String?> =
        ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { proxy ->
            val request = java.util.concurrent.CompletableFuture<String>()
            val running =
                thread(isDaemon = true) {
                    proxy.accept().use { socket ->
                        socket.soTimeout = 3_000
                        val input = socket.getInputStream().bufferedReader()
                        request.complete(input.readLine())
                        while (!input.readLine().isNullOrEmpty()) { /* consume headers */ }
                        if (status != null) {
                            socket.getOutputStream().write(
                                "HTTP/1.1 $status\r\nContent-Length: 0\r\nLocation: http://never.invalid/\r\n\r\n"
                                    .toByteArray(),
                            )
                            if (tlsAlert) {
                                val stream = socket.getInputStream()
                                val record = stream.readNBytes(5)
                                val length = ((record[3].toInt() and 255) shl 8) or (record[4].toInt() and 255)
                                stream.readNBytes(length)
                                // A fatal TLS handshake_failure alert inside an established tunnel.
                                socket.getOutputStream().write(byteArrayOf(0x15, 0x03, 0x03, 0, 2, 2, 40))
                                runCatching { stream.read() }
                            }
                        } else {
                            runCatching { socket.getInputStream().read() }
                        }
                    }
                }
            val tested = probe(scheme, if (status == null) 300 else 3_000).test(route(proxy.localPort))
            running.join(1000)
            tested to request.getNow(null)
        }

    private fun probe(
        scheme: String,
        timeout: Long = 3_000,
    ) = HttpOutboundProxyProbe(URI("$scheme://origin.invalid/"), connectTimeoutMs = timeout, requestTimeoutMs = timeout)

    private fun route(port: Int) = OutboundNetworkRoute(NetworkRoute.Via("test", ProxyEndpoint("127.0.0.1", port)), null)
}
