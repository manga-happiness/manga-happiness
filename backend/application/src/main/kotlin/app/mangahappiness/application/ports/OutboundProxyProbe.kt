package app.mangahappiness.application.ports

import app.mangahappiness.application.models.OutboundNetworkRoute
import app.mangahappiness.application.models.ProxyTestResult

fun interface OutboundProxyProbe {
    fun test(route: OutboundNetworkRoute): ProxyTestResult
}
