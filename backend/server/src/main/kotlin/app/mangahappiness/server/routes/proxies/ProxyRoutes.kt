package app.mangahappiness.server.routes.proxies

import app.mangahappiness.application.models.OutboundProxyEdit
import app.mangahappiness.application.models.OutboundProxyFailure
import app.mangahappiness.application.models.OutboundProxyView
import app.mangahappiness.application.models.ProxyCredentialEdit
import app.mangahappiness.application.models.ProxyCredentials
import app.mangahappiness.application.models.ProxyTestResult
import app.mangahappiness.application.models.SourceProxyEdit
import app.mangahappiness.application.models.SourceProxyView
import app.mangahappiness.domain.models.proxies.EmptyProxyCoverage
import app.mangahappiness.domain.models.proxies.InvalidProxyAddress
import app.mangahappiness.domain.models.proxies.OutboundProxy
import app.mangahappiness.domain.models.proxies.ProxyCategory
import app.mangahappiness.domain.models.proxies.ProxyCoverage
import app.mangahappiness.domain.models.proxies.ProxyEndpoint
import app.mangahappiness.domain.models.proxies.SourceProxyMode
import app.mangahappiness.server.http.ApiError
import app.mangahappiness.server.http.ApiErrors
import app.mangahappiness.server.http.CacheControls
import app.mangahappiness.server.http.InvalidRequest
import app.mangahappiness.server.http.blocking
import app.mangahappiness.server.http.components
import app.mangahappiness.server.http.pathParameter
import app.mangahappiness.server.http.query
import app.mangahappiness.server.http.receiveJson
import app.mangahappiness.server.http.respondFresh
import app.mangahappiness.server.http.session
import io.ktor.http.HttpStatusCode
import io.ktor.server.plugins.statuspages.StatusPagesConfig
import io.ktor.server.routing.Route
import io.ktor.server.routing.application
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.put
import io.ktor.server.routing.route
import kotlinx.serialization.Serializable

internal fun Route.proxyRoutes() {
    val proxies = application.components.proxies
    val tester = application.components.sources.proxyTester
    route("/api/settings/proxies") {
        get { call.respondFresh(ProxyListBody.from(call.blocking { proxies.list() })) }
        put {
            val request = call.receiveJson<ProxyListRequest>()
            val revision = request.listRevision.proxyRevision()
            val entries = request.proxies.map(ProxyEntryRequest::edit)
            call.respondFresh(ProxyListBody.from(call.blocking { proxies.replaceList(revision, entries) }))
        }
    }
    post("/api/settings/proxies/test") {
        val draft = call.receiveJson<ProxyTestRequest>()
        val admin = call.session().user.id
        call.respondFresh(ProxyTestBody.from(call.blocking { tester.test(admin, draft.endpoint(), draft.credentials(), draft.existingId) }))
    }
    route("/api/sources/{sourceId}/proxy") {
        get {
            val sourceId = call.pathParameter("sourceId")
            call.respondFresh(SourceProxyBody.from(call.blocking { proxies.source(sourceId) }))
        }
        put {
            val sourceId = call.pathParameter("sourceId")
            val request = call.receiveJson<SourceProxyRequest>()
            val revision = request.revision?.proxyRevision()
            val edit = request.edit()
            call.respondFresh(SourceProxyBody.from(call.blocking { proxies.saveSource(sourceId, revision, edit) }))
        }
        delete {
            val sourceId = call.pathParameter("sourceId")
            val revision = call.query("revision")?.proxyRevision()
            call.respondFresh(SourceProxyBody.from(call.blocking { proxies.removeSource(sourceId, revision) }))
        }
    }
    post("/api/sources/{sourceId}/proxy/test") {
        val sourceId = call.pathParameter("sourceId")
        val draft = call.receiveJson<ProxyTestRequest>()
        val admin = call.session().user.id
        call.respondFresh(
            ProxyTestBody.from(call.blocking { tester.test(admin, draft.endpoint(), draft.credentials(), sourceId = sourceId) }),
        )
    }
}

internal fun StatusPagesConfig.proxyErrors() {
    exception<OutboundProxyFailure> { call, error ->
        val status =
            when (error.code) {
                OutboundProxyFailure.STALE_REVISION -> HttpStatusCode.Conflict
                OutboundProxyFailure.SOURCE_NOT_FOUND -> HttpStatusCode.NotFound
                OutboundProxyFailure.TEST_RATE_LIMITED -> HttpStatusCode.TooManyRequests
                else -> HttpStatusCode.BadRequest
            }
        ApiErrors.respond(call, status, ApiError(error.code), CacheControls.NO_STORE)
    }
    exception<InvalidProxyAddress> { call, _ ->
        ApiErrors.respond(call, HttpStatusCode.BadRequest, ApiError("INVALID_PROXY_ADDRESS"), CacheControls.NO_STORE)
    }
    exception<EmptyProxyCoverage> { call, _ ->
        ApiErrors.respond(call, HttpStatusCode.BadRequest, ApiError("EMPTY_PROXY_COVERAGE"), CacheControls.NO_STORE)
    }
}

@Serializable
private class ProxyTestRequest(
    private val host: String,
    private val port: Int,
    private val username: String = "",
    private val password: String = "",
    private val remove: Boolean = false,
    val existingId: String? = null,
) {
    fun endpoint() = ProxyEndpoint(host, port)

    fun credentials() = ProxyCredentialRequest(username, password, remove).edit()
}

@Serializable
private data class ProxyTestBody(
    val status: String,
    val latencyMs: Long?,
) {
    companion object {
        fun from(result: ProxyTestResult) = ProxyTestBody(result.status.name, result.latencyMs)
    }
}

@Serializable
private data class ProxyListRequest(
    val listRevision: String,
    val proxies: List<ProxyEntryRequest>,
)

@Serializable
private data class ProxyEntryRequest(
    val id: String? = null,
    val name: String,
    val enabled: Boolean,
    val address: String,
    val allCategories: Boolean = false,
    val categories: Set<ProxyCategory> = emptySet(),
    val credential: ProxyCredentialRequest? = null,
) {
    fun edit() =
        OutboundProxyEdit(
            id,
            name,
            enabled,
            ProxyEndpoint.parse(address),
            if (allCategories) ProxyCoverage.All else ProxyCoverage.Selected(categories),
            credential?.edit() ?: ProxyCredentialEdit.Keep,
        )
}

@Serializable
private data class SourceProxyRequest(
    val revision: String? = null,
    val mode: SourceProxyMode,
    val address: String? = null,
    val credential: ProxyCredentialRequest? = null,
) {
    fun edit() = SourceProxyEdit(mode, address?.let(ProxyEndpoint::parse), credential?.edit() ?: ProxyCredentialEdit.Keep)
}

@Serializable
private class ProxyCredentialRequest(
    private val username: String = "",
    private val password: String = "",
    private val remove: Boolean = false,
) {
    fun edit(): ProxyCredentialEdit =
        when {
            remove && username.isEmpty() && password.isEmpty() -> ProxyCredentialEdit.Remove
            remove -> throw InvalidRequest()
            username.isEmpty() && password.isEmpty() -> ProxyCredentialEdit.Keep
            else -> ProxyCredentialEdit.Set(ProxyCredentials(username, password))
        }
}

@Serializable
private data class ProxyListBody(
    val listRevision: String,
    val proxies: List<ProxyEntryBody>,
    val effective: Map<ProxyCategory, String?>,
) {
    companion object {
        fun from(view: OutboundProxyView) =
            ProxyListBody(
                view.list.revision.toString(),
                view.list.proxies.map { ProxyEntryBody.from(it, it.id in view.unused) },
                view.effective,
            )
    }
}

@Serializable
private data class ProxyEntryBody(
    val id: String,
    val name: String,
    val enabled: Boolean,
    val address: String,
    val allCategories: Boolean,
    val categories: Set<ProxyCategory>,
    val hasCredential: Boolean,
    val credentialMissing: Boolean,
    val unused: Boolean,
) {
    companion object {
        fun from(
            proxy: OutboundProxy,
            unused: Boolean,
        ) = ProxyEntryBody(
            proxy.id,
            proxy.name,
            proxy.enabled,
            proxy.endpoint.address(),
            proxy.coverage == ProxyCoverage.All,
            (proxy.coverage as? ProxyCoverage.Selected)?.categories.orEmpty(),
            proxy.hasCredential,
            proxy.credentialMissing,
            unused,
        )
    }
}

@Serializable
private data class SourceProxyBody(
    val revision: String?,
    val mode: SourceProxyMode,
    val address: String?,
    val hasCredential: Boolean,
    val credentialMissing: Boolean,
    val inheritedProxyName: String?,
) {
    companion object {
        fun from(view: SourceProxyView) =
            SourceProxyBody(
                view.configuration.revision
                    .takeIf { it != 0L }
                    ?.toString(),
                view.configuration.mode,
                view.configuration.endpoint?.address(),
                view.configuration.hasCredential,
                view.configuration.credentialMissing,
                view.inheritedProxyName,
            )
    }
}

private fun ProxyEndpoint.address(): String = "http://${if (':' in host) "[$host]" else host}:$port"

private fun String.proxyRevision(): Long = toLongOrNull()?.takeIf { it >= 0 } ?: throw InvalidRequest()
