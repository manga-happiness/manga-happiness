package app.mangahappiness.infrastructure.http

import app.mangahappiness.application.models.OutboundNetworkRoute
import app.mangahappiness.application.models.RenderedRequest
import app.mangahappiness.domain.models.proxies.NetworkRoute
import app.mangahappiness.domain.models.proxies.ProxyEndpoint
import app.mangahappiness.infrastructure.distribution.HttpSourceRepositoryDistribution
import app.mangahappiness.infrastructure.runtime.releases.RunnerReleaseConfiguration
import app.mangahappiness.infrastructure.runtime.releases.RunnerReleaseHttp
import app.mangahappiness.infrastructure.trackers.exchange
import app.mangahappiness.infrastructure.trackers.trackerHttpClient
import app.mangahappiness.infrastructure.webhooks.HttpWebhookSender
import com.sun.net.httpserver.HttpServer
import io.ktor.http.HttpMethod
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.net.InetSocketAddress
import java.net.URI
import java.nio.file.Path

class OutboundCategoriesTest {
    @TempDir
    lateinit var directory: Path

    @Test
    fun `every backend category uses its selected proxy including a loopback webhook`() {
        val general = java.util.concurrent.CopyOnWriteArrayList<String>()
        val tracker = mutableListOf<String>()
        val allProxy = proxy(general)
        val trackerProxy = proxy(tracker)
        val generalRoute = { route(allProxy) }
        val trackerRoute = { route(trackerProxy) }
        val origin = "http://127.0.0.1:9"
        try {
            HttpWebhookSender(route = generalRoute).use {
                assertEquals(200, it.send(RenderedRequest("POST", "$origin/webhook", emptyList(), null)))
            }
            HttpSourceRepositoryDistribution(allowLocalHttp = true, route = generalRoute).use {
                assertEquals("Fixture", it.index("$origin/index", emptyList()).catalog.name)
            }
            val configuration =
                RunnerReleaseConfiguration("example/releases", directory, URI(origin), setOf("127.0.0.1:9"), allowHttp = true)
            RunnerReleaseHttp(configuration, route = generalRoute).use {
                assertEquals("release", it.bytes(URI("$origin/release"), 100).decodeToString())
            }
            trackerHttpClient(trackerRoute).use {
                assertEquals(200, it.exchange(HttpMethod.Get, "$origin/tracker", emptyMap(), limit = 100).code)
            }
            assertEquals(listOf("POST /webhook", "GET /index", "GET /release"), general.toList())
            assertEquals(listOf("GET /tracker"), tracker.toList())
        } finally {
            allProxy.stop(0)
            trackerProxy.stop(0)
        }
    }

    private fun proxy(paths: MutableList<String>): HttpServer =
        HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            createContext("/") { exchange ->
                exchange.use {
                    val path = it.requestURI.path
                    paths.add("${it.requestMethod} $path")
                    val response =
                        when (path) {
                            "/index" -> """{"indexVersion":1,"name":"Fixture","sources":[]}"""
                            "/release" -> "release"
                            else -> "{}"
                        }.toByteArray()
                    it.requestBody.readAllBytes()
                    it.sendResponseHeaders(200, response.size.toLong())
                    it.responseBody.write(response)
                }
            }
            start()
        }

    private fun route(server: HttpServer) =
        OutboundNetworkRoute(
            NetworkRoute.Via(server.address.port.toString(), ProxyEndpoint("127.0.0.1", server.address.port)),
            null,
        )
}
