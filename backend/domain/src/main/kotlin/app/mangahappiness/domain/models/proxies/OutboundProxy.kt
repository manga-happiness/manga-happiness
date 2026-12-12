package app.mangahappiness.domain.models.proxies

data class OutboundProxy(
    val id: String,
    val name: String,
    val enabled: Boolean,
    val endpoint: ProxyEndpoint,
    val coverage: ProxyCoverage,
    val hasCredential: Boolean,
    val revision: Long,
    val credentialMissing: Boolean = false,
)
