package app.mangahappiness.domain.models.proxies

data class SourceProxyConfiguration(
    val mode: SourceProxyMode = SourceProxyMode.INHERIT,
    val endpoint: ProxyEndpoint? = null,
    val hasCredential: Boolean = false,
    val revision: Long = 0,
    val credentialMissing: Boolean = false,
) {
    init {
        require((mode == SourceProxyMode.OVERRIDE) == (endpoint != null))
        require(!hasCredential || mode == SourceProxyMode.OVERRIDE)
    }
}
