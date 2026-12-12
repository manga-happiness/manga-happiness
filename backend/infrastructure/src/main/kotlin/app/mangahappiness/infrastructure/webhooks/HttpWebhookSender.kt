package app.mangahappiness.infrastructure.webhooks

import app.mangahappiness.application.WebhookSendFailure
import app.mangahappiness.application.WebhookSender
import app.mangahappiness.application.models.OutboundNetworkRoute
import app.mangahappiness.application.models.RenderedRequest
import app.mangahappiness.infrastructure.http.OutboundClient
import io.ktor.client.network.sockets.ConnectTimeoutException
import io.ktor.client.plugins.HttpRequestTimeoutException
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.request.HttpRequestBuilder
import io.ktor.client.request.prepareRequest
import io.ktor.client.request.setBody
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.content.ByteArrayContent
import io.ktor.http.takeFrom
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import java.io.IOException
import java.net.URI
import java.net.URISyntaxException
import java.time.Duration

/**
 * Sends webhook requests with the Ktor client on the JDK engine: 5 seconds to connect, 15 per request
 * (until the response status), and redirects never followed (a redirect answers as its status). No
 * cookies, authentication or logging; the response body is discarded. Rendered URLs and header
 * values never reach logs or failures.
 */
class HttpWebhookSender(
    connectTimeout: Duration = Duration.ofSeconds(5),
    requestTimeout: Duration = Duration.ofSeconds(15),
    route: () -> OutboundNetworkRoute = { OutboundNetworkRoute.DIRECT },
) : WebhookSender,
    AutoCloseable {
    private val client =
        OutboundClient(route) {
            followRedirects = false
            expectSuccess = false
            useDefaultTransformers = false
            install(HttpTimeout) {
                connectTimeoutMillis = connectTimeout.toMillis()
                requestTimeoutMillis = requestTimeout.toMillis()
            }
        }

    override fun send(request: RenderedRequest): Int {
        val uri =
            try {
                URI(request.url).also { if (it.scheme?.lowercase() !in setOf("http", "https") || it.host == null) invalid() }
            } catch (_: URISyntaxException) {
                invalid()
            }
        return try {
            runBlocking {
                client.execute { it.prepareRequest { build(request, uri) }.execute { response -> response.status.value } }
            }
        } catch (_: HttpRequestTimeoutException) {
            throw WebhookSendFailure(WebhookSendFailure.TIMEOUT)
        } catch (_: ConnectTimeoutException) {
            throw WebhookSendFailure(WebhookSendFailure.TIMEOUT)
        } catch (_: java.net.SocketTimeoutException) {
            throw WebhookSendFailure(WebhookSendFailure.TIMEOUT)
        } catch (_: IOException) {
            throw WebhookSendFailure(WebhookSendFailure.CONNECTION_FAILED)
        } catch (_: IllegalArgumentException) {
            throw WebhookSendFailure(WebhookSendFailure.CONNECTION_FAILED)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            throw WebhookSendFailure(WebhookSendFailure.CONNECTION_FAILED)
        } catch (_: CancellationException) {
            throw WebhookSendFailure(WebhookSendFailure.CONNECTION_FAILED)
        }
    }

    private fun HttpRequestBuilder.build(
        request: RenderedRequest,
        uri: URI,
    ) {
        method = HttpMethod(request.method)
        url.takeFrom(uri)
        request.headers.forEach { (name, value) -> headers.append(name, value) }
        // The JDK client's own User-Agent, as before, unless the webhook sets one.
        if (headers[HttpHeaders.UserAgent] == null) headers.append(HttpHeaders.UserAgent, JDK_USER_AGENT)
        request.body?.let { setBody(ByteArrayContent(it.toByteArray(Charsets.UTF_8))) }
    }

    private fun invalid(): Nothing = throw WebhookSendFailure(WebhookSendFailure.CONNECTION_FAILED)

    override fun close() = client.close()

    fun refreshNetwork() = client.refresh()

    private companion object {
        val JDK_USER_AGENT = "Java-http-client/" + System.getProperty("java.version")
    }
}
