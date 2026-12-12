package app.mangahappiness.application.ports

import app.mangahappiness.domain.models.proxies.NetworkPlanDiff

fun interface OutboundProxyChanges {
    fun changed(diff: NetworkPlanDiff)
}
