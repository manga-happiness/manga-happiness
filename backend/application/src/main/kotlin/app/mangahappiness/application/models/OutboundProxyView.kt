package app.mangahappiness.application.models

import app.mangahappiness.domain.models.proxies.ProxyCategory

data class OutboundProxyView(
    val list: OutboundProxyList,
    val effective: Map<ProxyCategory, String?>,
    val unused: Set<String>,
)
