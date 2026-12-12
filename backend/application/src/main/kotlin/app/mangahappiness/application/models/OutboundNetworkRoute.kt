package app.mangahappiness.application.models

import app.mangahappiness.domain.models.proxies.NetworkRoute

data class OutboundNetworkRoute(
    val route: NetworkRoute,
    val credentials: ProxyCredentials?,
) {
    companion object {
        val DIRECT = OutboundNetworkRoute(NetworkRoute.Direct, null)
    }
}
