package app.mangahappiness.domain.models.proxies

data class NetworkPlanDiff(
    val categories: Set<ProxyCategory>,
    val sources: Set<String>,
)
