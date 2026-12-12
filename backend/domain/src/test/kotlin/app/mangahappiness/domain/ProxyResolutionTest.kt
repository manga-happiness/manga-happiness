package app.mangahappiness.domain

import app.mangahappiness.domain.models.proxies.NetworkPlanDiff
import app.mangahappiness.domain.models.proxies.NetworkRoute
import app.mangahappiness.domain.models.proxies.OutboundProxy
import app.mangahappiness.domain.models.proxies.ProxyCategory
import app.mangahappiness.domain.models.proxies.ProxyCoverage
import app.mangahappiness.domain.models.proxies.ProxyEndpoint
import app.mangahappiness.domain.models.proxies.SourceProxyConfiguration
import app.mangahappiness.domain.models.proxies.SourceProxyMode
import app.mangahappiness.domain.services.ProxyResolutionBusinessService
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Test

class ProxyResolutionTest {
    private val all = proxy("all", ProxyCoverage.All)
    private val trackers = proxy("trackers", ProxyCoverage.Selected(setOf(ProxyCategory.TRACKERS)))
    private val overrideAddress = ProxyEndpoint("override.example", 8080)
    private val modes =
        mapOf(
            "inherits" to SourceProxyConfiguration(),
            "overrides" to SourceProxyConfiguration(SourceProxyMode.OVERRIDE, overrideAddress, hasCredential = true),
            "disabled" to SourceProxyConfiguration(SourceProxyMode.DISABLED),
        )

    @Test
    fun `first active match wins and active shadowed entries are unused`() {
        val inactive = all.copy(id = "inactive", enabled = false)
        val shadowed = proxy("shadowed", ProxyCoverage.Selected(setOf(ProxyCategory.SOURCES)))
        val list = listOf(inactive, trackers, all, shadowed)
        val plan = ProxyResolutionBusinessService.resolve(list, modes)

        assertEquals(
            ProxyCategory.entries.associateWith { if (it == ProxyCategory.TRACKERS) trackers.id else all.id },
            plan.categories.mapValues { (_, route) -> (route as NetworkRoute.Via).proxyId },
        )
        assertEquals(setOf(shadowed.id), ProxyResolutionBusinessService.unused(list, plan))
    }

    @Test
    fun `source mode takes precedence over list and routes are opaque`() {
        val host = "override.example"
        val sensitiveLookingId = "$host-user-secret"
        val configured = modes + (sensitiveLookingId to modes.getValue("overrides"))
        val plan = ProxyResolutionBusinessService.resolve(listOf(all), configured)
        assertEquals(plan.categories.getValue(ProxyCategory.SOURCES), plan.sources.getValue("inherits"))
        assertEquals(overrideAddress, (plan.sources.getValue("overrides") as NetworkRoute.Via).endpoint)
        assertEquals(NetworkRoute.Direct, plan.sources.getValue("disabled"))
        val routeId = plan.sources.getValue(sensitiveLookingId).routeId
        listOf(host, "user", "secret").forEach { value ->
            assertFalse(routeId.contains(value))
        }
    }

    @Test
    fun `changes invalidate only effective routes that differ`() {
        val list = listOf(all, trackers)
        val before = ProxyResolutionBusinessService.resolve(list, modes)
        val reordered = ProxyResolutionBusinessService.resolve(list.reversed(), modes)
        val shadowedEdit = ProxyResolutionBusinessService.resolve(listOf(all, trackers.copy(revision = 2)), modes)
        val changed = ProxyResolutionBusinessService.resolve(listOf(all.copy(revision = 2)), modes)

        assertEquals(NetworkPlanDiff(setOf(ProxyCategory.TRACKERS), emptySet()), ProxyResolutionBusinessService.diff(before, reordered))
        assertEquals(NetworkPlanDiff(emptySet(), emptySet()), ProxyResolutionBusinessService.diff(before, shadowedEdit))
        assertEquals(
            NetworkPlanDiff(ProxyCategory.entries.toSet(), setOf("inherits")),
            ProxyResolutionBusinessService.diff(before, changed),
        )
    }

    private fun proxy(
        id: String,
        coverage: ProxyCoverage,
    ): OutboundProxy = OutboundProxy(id, id, true, ProxyEndpoint("$id.example", 3128), coverage, false, 1)
}
