package app.mangahappiness.application.models

import app.mangahappiness.domain.models.proxies.OutboundProxy

data class OutboundProxyList(
    val revision: Long,
    val proxies: List<OutboundProxy>,
)
