package app.mangahappiness.domain.models.proxies

sealed interface ProxyCoverage {
    data object All : ProxyCoverage

    data class Selected(
        val categories: Set<ProxyCategory>,
    ) : ProxyCoverage {
        init {
            if (categories.isEmpty()) throw EmptyProxyCoverage()
        }
    }
}
