package app.mangahappiness.domain.services

import app.mangahappiness.domain.models.proxies.NetworkPlan
import app.mangahappiness.domain.models.proxies.NetworkPlanDiff
import app.mangahappiness.domain.models.proxies.NetworkRoute
import app.mangahappiness.domain.models.proxies.OutboundProxy
import app.mangahappiness.domain.models.proxies.ProxyCategory
import app.mangahappiness.domain.models.proxies.ProxyCoverage
import app.mangahappiness.domain.models.proxies.SourceProxyConfiguration
import app.mangahappiness.domain.models.proxies.SourceProxyMode
import java.security.MessageDigest
import java.util.HexFormat

object ProxyResolutionBusinessService {
    /** Include every installed source in [modes], with the default configuration when no mode is saved. */
    fun resolve(
        list: List<OutboundProxy>,
        modes: Map<String, SourceProxyConfiguration>,
    ): NetworkPlan {
        val categories =
            ProxyCategory.entries.associateWith { category ->
                val proxy = list.firstOrNull { it.enabled && covers(it.coverage, category) }
                if (proxy == null) {
                    NetworkRoute.Direct
                } else {
                    NetworkRoute.Via(routeId("list", proxy.id, proxy.revision), proxy.endpoint, proxy.id)
                }
            }
        val sources =
            modes.mapValues { (sourceId, configuration) ->
                when (configuration.mode) {
                    SourceProxyMode.INHERIT -> {
                        categories.getValue(ProxyCategory.SOURCES)
                    }

                    SourceProxyMode.OVERRIDE -> {
                        NetworkRoute.Via(
                            routeId("source", sourceId, configuration.revision),
                            requireNotNull(configuration.endpoint),
                        )
                    }

                    SourceProxyMode.DISABLED -> {
                        NetworkRoute.Direct
                    }
                }
            }
        return NetworkPlan(categories, sources)
    }

    fun unused(
        list: List<OutboundProxy>,
        plan: NetworkPlan,
    ): Set<String> {
        val effective =
            plan.categories.values
                .filterIsInstance<NetworkRoute.Via>()
                .mapNotNullTo(mutableSetOf()) { it.proxyId }
        return list.filter { it.enabled && it.id !in effective }.mapTo(mutableSetOf()) { it.id }
    }

    fun diff(
        before: NetworkPlan,
        after: NetworkPlan,
    ): NetworkPlanDiff =
        NetworkPlanDiff(
            changedRoutes(before.categories, after.categories),
            changedRoutes(before.sources, after.sources),
        )

    private fun covers(
        coverage: ProxyCoverage,
        category: ProxyCategory,
    ): Boolean =
        when (coverage) {
            ProxyCoverage.All -> true
            is ProxyCoverage.Selected -> category in coverage.categories
        }

    private fun <K> changedRoutes(
        before: Map<K, NetworkRoute>,
        after: Map<K, NetworkRoute>,
    ): Set<K> =
        (before.keys + after.keys)
            .filterTo(mutableSetOf()) { before[it]?.routeId != after[it]?.routeId }

    private fun routeId(
        scope: String,
        id: String,
        revision: Long,
    ): String {
        val digest = MessageDigest.getInstance("SHA-256").digest("$scope:$id:$revision".toByteArray())
        return HexFormat.of().formatHex(digest)
    }
}
