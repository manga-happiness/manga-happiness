package app.mangahappiness.application.services

import app.mangahappiness.application.models.OutboundProxyFailure
import app.mangahappiness.application.models.ProxyCredentialEdit
import app.mangahappiness.application.models.ProxyTestResult
import app.mangahappiness.application.ports.OutboundProxyProbe
import app.mangahappiness.domain.models.proxies.ProxyEndpoint

class OutboundProxyTester(
    private val proxies: OutboundProxyService,
    private val probe: OutboundProxyProbe,
    private val now: () -> Long = System::currentTimeMillis,
) {
    private val attempts = mutableMapOf<String, ArrayDeque<Long>>()

    fun test(
        adminId: String,
        endpoint: ProxyEndpoint,
        credential: ProxyCredentialEdit,
        existingId: String? = null,
        sourceId: String? = null,
    ): ProxyTestResult {
        admit(adminId)
        return probe.test(proxies.draft(endpoint, credential, existingId, sourceId))
    }

    @Synchronized
    private fun admit(adminId: String) {
        val time = now()
        attempts.values.forEach { queue ->
            while (queue.firstOrNull()?.let { it <= time - WINDOW_MILLIS } == true) queue.removeFirst()
        }
        attempts.entries.removeIf { it.value.isEmpty() }
        val queue = attempts.getOrPut(adminId) { ArrayDeque() }
        if (queue.size >= 10) throw OutboundProxyFailure(OutboundProxyFailure.TEST_RATE_LIMITED)
        queue.addLast(time)
    }

    private companion object {
        const val WINDOW_MILLIS = 60_000L
    }
}
