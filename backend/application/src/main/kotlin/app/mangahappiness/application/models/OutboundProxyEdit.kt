package app.mangahappiness.application.models

import app.mangahappiness.domain.models.proxies.ProxyCoverage
import app.mangahappiness.domain.models.proxies.ProxyEndpoint

data class OutboundProxyEdit(
    val id: String?,
    val name: String,
    val enabled: Boolean,
    val endpoint: ProxyEndpoint,
    val coverage: ProxyCoverage,
    val credentials: ProxyCredentialEdit,
)
