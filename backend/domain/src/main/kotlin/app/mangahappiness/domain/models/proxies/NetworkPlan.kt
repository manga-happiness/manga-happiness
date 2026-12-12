package app.mangahappiness.domain.models.proxies

data class NetworkPlan(
    val categories: Map<ProxyCategory, NetworkRoute>,
    val sources: Map<String, NetworkRoute>,
)
