package app.mangahappiness.domain.models.proxies

sealed interface NetworkRoute {
    val routeId: String

    data object Direct : NetworkRoute {
        override val routeId: String = "direct"
    }

    data class Via(
        override val routeId: String,
        val endpoint: ProxyEndpoint,
        val proxyId: String? = null,
    ) : NetworkRoute
}
