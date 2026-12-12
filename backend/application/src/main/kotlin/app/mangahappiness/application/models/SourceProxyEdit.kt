package app.mangahappiness.application.models

import app.mangahappiness.domain.models.proxies.ProxyEndpoint
import app.mangahappiness.domain.models.proxies.SourceProxyMode

data class SourceProxyEdit(
    val mode: SourceProxyMode,
    val endpoint: ProxyEndpoint?,
    val credentials: ProxyCredentialEdit,
)
