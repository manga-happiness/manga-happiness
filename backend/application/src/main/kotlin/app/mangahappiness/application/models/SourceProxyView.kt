package app.mangahappiness.application.models

import app.mangahappiness.domain.models.proxies.SourceProxyConfiguration

data class SourceProxyView(
    val configuration: SourceProxyConfiguration,
    val inheritedProxyName: String?,
)
