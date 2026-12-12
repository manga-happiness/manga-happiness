package app.mangahappiness.infrastructure.http

import app.mangahappiness.application.models.OutboundNetworkRoute
import app.mangahappiness.application.models.ProxyTestResult
import app.mangahappiness.application.models.ProxyTestStatus
import app.mangahappiness.application.ports.OutboundProxyProbe
import app.mangahappiness.infrastructure.http.OutboundClient.Companion.configureRoute
import java.io.IOException
import java.net.SocketTimeoutException
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.net.http.HttpTimeoutException
import java.time.Duration
import java.util.concurrent.atomic.AtomicBoolean
import javax.net.ssl.SSLException
import kotlin.time.Duration.Companion.nanoseconds

class HttpOutboundProxyProbe(
    private val origin: URI,
    private val connectTimeoutMs: Long = 5_000,
    private val requestTimeoutMs: Long = 10_000,
) : OutboundProxyProbe {
    override fun test(route: OutboundNetworkRoute): ProxyTestResult {
        val start = System.nanoTime()
        val destinationChallenged = AtomicBoolean()
        val status =
            try {
                val request =
                    HttpRequest
                        .newBuilder(origin)
                        .timeout(Duration.ofMillis(requestTimeoutMs))
                        .HEAD()
                        .build()
                HttpClient
                    .newBuilder()
                    .connectTimeout(Duration.ofMillis(connectTimeoutMs))
                    .followRedirects(HttpClient.Redirect.NEVER)
                    .configureRoute(route) { destinationChallenged.set(true) }
                    .build()
                    .use { client ->
                        when (client.send(request, HttpResponse.BodyHandlers.discarding()).statusCode()) {
                            407 -> ProxyTestStatus.PROXY_AUTH_REJECTED
                            in 200..499 -> ProxyTestStatus.OK
                            else -> ProxyTestStatus.TUNNEL_REFUSED
                        }
                    }
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                ProxyTestStatus.TIMEOUT
            } catch (failure: IOException) {
                classify(failure, destinationChallenged.get())
            }
        val elapsed = (System.nanoTime() - start).nanoseconds.inWholeMilliseconds
        return ProxyTestResult(status, elapsed.takeIf { status == ProxyTestStatus.OK })
    }

    private fun classify(
        failure: IOException,
        destinationChallenged: Boolean,
    ): ProxyTestStatus {
        val causes = generateSequence<Throwable>(failure) { it.cause }.take(16).toList()
        if (causes.any { it is HttpTimeoutException || it is SocketTimeoutException }) return ProxyTestStatus.TIMEOUT
        if (causes.any { it is SSLException }) return ProxyTestStatus.TLS_ERROR
        if (destinationChallenged && causes.any { it.message == "No credentials provided" }) return ProxyTestStatus.OK
        // Only the proxy authenticator can supply credentials to this client.
        if (causes.any { AUTH_RETRIES_EXHAUSTED.matches(it.message.orEmpty()) }) return ProxyTestStatus.PROXY_AUTH_REJECTED
        val tunnelStatus =
            causes.firstNotNullOfOrNull {
                val message = it.message ?: return@firstNotNullOfOrNull null
                TUNNEL_ERROR
                    .matchEntire(message)
                    ?.groupValues
                    ?.get(1)
                    ?.toInt()
            }
        return when (tunnelStatus) {
            null -> ProxyTestStatus.PROXY_UNREACHABLE
            407 -> ProxyTestStatus.PROXY_AUTH_REJECTED
            else -> ProxyTestStatus.TUNNEL_REFUSED
        }
    }

    private companion object {
        val TUNNEL_ERROR = Regex("Tunnel failed, got: ([0-9]{3})")
        val AUTH_RETRIES_EXHAUSTED = Regex("too many authentication attempts\\. Limit: [0-9]+")
    }
}
