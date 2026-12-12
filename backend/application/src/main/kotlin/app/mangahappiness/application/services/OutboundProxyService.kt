package app.mangahappiness.application.services

import app.mangahappiness.application.models.OutboundNetworkRoute
import app.mangahappiness.application.models.OutboundProxyEdit
import app.mangahappiness.application.models.OutboundProxyFailure
import app.mangahappiness.application.models.OutboundProxyList
import app.mangahappiness.application.models.OutboundProxyView
import app.mangahappiness.application.models.ProxyCredentialEdit
import app.mangahappiness.application.models.SourceProxyEdit
import app.mangahappiness.application.models.SourceProxyView
import app.mangahappiness.application.ports.OutboundProxyChanges
import app.mangahappiness.application.stores.OutboundProxyStore
import app.mangahappiness.application.stores.SourceInstallationStore
import app.mangahappiness.domain.models.proxies.NetworkPlan
import app.mangahappiness.domain.models.proxies.NetworkRoute
import app.mangahappiness.domain.models.proxies.ProxyCategory
import app.mangahappiness.domain.models.proxies.ProxyEndpoint
import app.mangahappiness.domain.models.proxies.SourceProxyConfiguration
import app.mangahappiness.domain.models.proxies.SourceProxyMode
import app.mangahappiness.domain.services.ProxyResolutionBusinessService

class OutboundProxyService(
    private val store: OutboundProxyStore,
    private val sources: SourceInstallationStore,
    private val changes: OutboundProxyChanges = OutboundProxyChanges {},
) {
    fun list(): OutboundProxyView = store.read { view(store.list(), modes()) }

    fun replaceList(
        revision: Long,
        entries: List<OutboundProxyEdit>,
    ): OutboundProxyView {
        val normalized =
            entries.map { edit ->
                val name = edit.name.trim()
                if (name.isEmpty() || name.length > 120 || name.any(Char::isISOControl)) {
                    throw OutboundProxyFailure(OutboundProxyFailure.INVALID_PROXY)
                }
                validate(edit.credentials)
                edit.copy(name = name)
            }
        return change { before, modes ->
            if (revision != before.revision) stale()
            val submittedIds = normalized.mapNotNull { it.id }
            val knownIds = before.proxies.mapTo(mutableSetOf()) { it.id }
            if (submittedIds.size != submittedIds.toSet().size || !knownIds.containsAll(submittedIds)) {
                throw OutboundProxyFailure(OutboundProxyFailure.UNKNOWN_PROXY)
            }
            if (!store.replaceList(revision, normalized)) stale()
            view(store.list(), modes)
        }
    }

    fun source(sourceId: String): SourceProxyView = store.read { sourceView(sourceId, store.list(), modes()) }

    fun saveSource(
        sourceId: String,
        revision: Long?,
        edit: SourceProxyEdit,
    ): SourceProxyView {
        if ((edit.mode == SourceProxyMode.OVERRIDE) != (edit.endpoint != null)) {
            throw OutboundProxyFailure(OutboundProxyFailure.INVALID_PROXY)
        }
        if (edit.mode != SourceProxyMode.OVERRIDE && edit.credentials is ProxyCredentialEdit.Set) {
            throw OutboundProxyFailure(OutboundProxyFailure.INVALID_PROXY)
        }
        validate(edit.credentials)
        return change { list, modes ->
            checkSource(sourceId, modes)
            if (!store.saveSourceMode(sourceId, revision, edit)) stale()
            sourceView(sourceId, list, modes())
        }
    }

    fun removeSource(
        sourceId: String,
        revision: Long?,
    ): SourceProxyView =
        change { list, modes ->
            checkSource(sourceId, modes)
            if (!store.removeSourceMode(sourceId, revision)) stale()
            sourceView(sourceId, list, modes())
        }

    fun route(category: ProxyCategory): OutboundNetworkRoute =
        store.read {
            val route = plan(store.list(), emptyMap()).categories.getValue(category)
            OutboundNetworkRoute(route, (route as? NetworkRoute.Via)?.proxyId?.let(store::listCredentials))
        }

    fun draft(
        endpoint: ProxyEndpoint,
        credential: ProxyCredentialEdit,
        existingId: String?,
        sourceId: String?,
    ): OutboundNetworkRoute {
        validate(credential)
        return store.read {
            if (sourceId != null && sources.installation(sourceId) == null) {
                throw OutboundProxyFailure(OutboundProxyFailure.SOURCE_NOT_FOUND)
            }
            val credentials =
                when (credential) {
                    ProxyCredentialEdit.Keep -> {
                        if (sourceId != null) store.sourceCredentials(sourceId) else existingId?.let(store::listCredentials)
                    }

                    ProxyCredentialEdit.Remove -> {
                        null
                    }

                    is ProxyCredentialEdit.Set -> {
                        credential.credentials
                    }
                }
            OutboundNetworkRoute(NetworkRoute.Via("test", endpoint), credentials)
        }
    }

    fun sourceRoutes(): Map<String, OutboundNetworkRoute> =
        store.read {
            val byProxy = mutableMapOf<String, OutboundNetworkRoute>()
            plan(store.list(), modes()).sources.mapValues { (sourceId, route) ->
                when (route) {
                    NetworkRoute.Direct -> {
                        OutboundNetworkRoute(route, null)
                    }

                    is NetworkRoute.Via -> {
                        val proxyId = route.proxyId
                        if (proxyId == null) {
                            OutboundNetworkRoute(route, store.sourceCredentials(sourceId))
                        } else {
                            byProxy.getOrPut(proxyId) { OutboundNetworkRoute(route, store.listCredentials(proxyId)) }
                        }
                    }
                }
            }
        }

    private fun <T> change(block: (OutboundProxyList, Map<String, SourceProxyConfiguration>) -> T): T {
        val (result, diff) =
            store.write {
                val list = store.list()
                val modes = modes()
                val before = plan(list, modes)
                val result = block(list, modes)
                val diff = ProxyResolutionBusinessService.diff(before, plan(store.list(), modes()))
                if (diff.categories.isNotEmpty() || diff.sources.isNotEmpty()) {
                    store.recordPlanChange()
                }
                result to diff
            }
        if (diff.categories.isNotEmpty() || diff.sources.isNotEmpty()) changes.changed(diff)
        return result
    }

    private fun modes(): Map<String, SourceProxyConfiguration> {
        val saved = store.sourceModes()
        return sources.installations().associate { it.sourceId to (saved[it.sourceId] ?: SourceProxyConfiguration()) }
    }

    private fun view(
        list: OutboundProxyList,
        modes: Map<String, SourceProxyConfiguration>,
    ): OutboundProxyView {
        val plan = plan(list, modes)
        return OutboundProxyView(
            list,
            plan.categories.mapValues { (_, route) -> (route as? NetworkRoute.Via)?.proxyId },
            ProxyResolutionBusinessService.unused(list.proxies, plan),
        )
    }

    private fun sourceView(
        sourceId: String,
        list: OutboundProxyList,
        modes: Map<String, SourceProxyConfiguration>,
    ): SourceProxyView {
        checkSource(sourceId, modes)
        val effective = plan(list, modes).categories.getValue(ProxyCategory.SOURCES) as? NetworkRoute.Via
        return SourceProxyView(modes.getValue(sourceId), list.proxies.find { it.id == effective?.proxyId }?.name)
    }

    private fun checkSource(
        sourceId: String,
        modes: Map<String, SourceProxyConfiguration>,
    ) {
        if (sourceId !in modes) throw OutboundProxyFailure(OutboundProxyFailure.SOURCE_NOT_FOUND)
    }

    private fun plan(
        list: OutboundProxyList,
        modes: Map<String, SourceProxyConfiguration>,
    ): NetworkPlan = ProxyResolutionBusinessService.resolve(list.proxies, modes)

    private fun validate(edit: ProxyCredentialEdit) {
        if (edit is ProxyCredentialEdit.Set) {
            val (username, password) = edit.credentials.let { it.username to it.password }
            if (
                username.isEmpty() || password.isEmpty() || username.length > 1024 || password.length > 4096 ||
                ':' in username || username.any(Char::isISOControl) || password.any(Char::isISOControl)
            ) {
                throw OutboundProxyFailure(OutboundProxyFailure.INVALID_PROXY)
            }
        }
    }

    private fun stale(): Nothing = throw OutboundProxyFailure(OutboundProxyFailure.STALE_REVISION)
}
