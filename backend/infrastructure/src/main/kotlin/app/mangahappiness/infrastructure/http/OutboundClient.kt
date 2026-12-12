package app.mangahappiness.infrastructure.http

import app.mangahappiness.application.models.OutboundNetworkRoute
import app.mangahappiness.application.models.ProxyCredentials
import app.mangahappiness.domain.models.proxies.NetworkRoute
import app.mangahappiness.domain.models.proxies.ProxyEndpoint
import io.ktor.client.HttpClient
import io.ktor.client.HttpClientConfig
import io.ktor.client.engine.HttpClientEngine
import io.ktor.client.engine.java.Java
import io.ktor.client.engine.java.JavaHttpConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.job
import java.net.Authenticator
import java.net.InetSocketAddress
import java.net.PasswordAuthentication
import java.net.ProxySelector
import java.net.http.HttpClient as JavaHttpClient

class OutboundClient(
    private val route: () -> OutboundNetworkRoute = { OutboundNetworkRoute.DIRECT },
    private val testEngine: HttpClientEngine? = null,
    private val configureJava: JavaHttpConfig.() -> Unit = {},
    private val configure: HttpClientConfig<*>.() -> Unit,
) : AutoCloseable {
    private val monitor = Any()
    private var slot: Slot? = null
    private var closed = false

    suspend fun <T> execute(block: suspend (HttpClient) -> T): T =
        try {
            coroutineScope {
                val job = currentCoroutineContext().job
                val selected =
                    synchronized(monitor) {
                        val active = select()
                        active.calls.add(job)
                        active
                    }
                try {
                    block(selected.client)
                } finally {
                    synchronized(monitor) { selected.calls.remove(job) }
                }
            }
        } catch (_: RouteChanged) {
            currentCoroutineContext().ensureActive()
            throw OutboundRouteChanged()
        }

    fun refresh() {
        synchronized(monitor) {
            if (slot != null) select()
        }
    }

    override fun close() {
        synchronized(monitor) {
            closed = true
            slot?.retire()
            slot = null
        }
    }

    private fun select(): Slot {
        check(!closed)
        val plan = route()
        val current = slot
        if (current?.routeId == plan.route.routeId) return current
        val replacement = Slot(plan.route.routeId, testEngine?.let { HttpClient(it, configure) } ?: build(plan, configureJava, configure))
        slot = replacement
        current?.retire()
        return replacement
    }

    private class Slot(
        val routeId: String,
        val client: HttpClient,
    ) {
        val calls = mutableSetOf<Job>()

        fun retire() {
            calls.toList().forEach { it.cancel(RouteChanged()) }
            client.close()
        }
    }

    private class RouteChanged : CancellationException("OUTBOUND_ROUTE_CHANGED")

    companion object {
        fun build(
            plan: OutboundNetworkRoute,
            configureJava: JavaHttpConfig.() -> Unit = {},
            configure: HttpClientConfig<*>.() -> Unit,
        ): HttpClient =
            HttpClient(Java) {
                configure()
                engine {
                    configureJava()
                    config { configureRoute(plan) }
                }
            }

        internal fun JavaHttpClient.Builder.configureRoute(
            plan: OutboundNetworkRoute,
            originChallenge: () -> Unit = {},
        ): JavaHttpClient.Builder {
            val endpoint = (plan.route as? NetworkRoute.Via)?.endpoint
            val proxyAddress = endpoint?.let { InetSocketAddress.createUnresolved(it.host, it.port) }
            proxy(ProxySelector.of(proxyAddress))
            val credentials = plan.credentials
            if (endpoint != null && credentials != null) {
                authenticator(ProxyAuthenticator(endpoint, credentials, originChallenge))
            }
            return this
        }
    }

    private class ProxyAuthenticator(
        private val endpoint: ProxyEndpoint,
        private val credentials: ProxyCredentials,
        private val originChallenge: () -> Unit,
    ) : Authenticator() {
        override fun getPasswordAuthentication(): PasswordAuthentication? {
            if (requestorType == RequestorType.SERVER) {
                originChallenge()
                return null
            }
            if (
                requestorType != RequestorType.PROXY ||
                requestingPort != endpoint.port ||
                !requestingHost?.removeSurrounding("[", "]").equals(endpoint.host, ignoreCase = true)
            ) {
                return null
            }
            return PasswordAuthentication(credentials.username, credentials.password.toCharArray())
        }
    }
}
