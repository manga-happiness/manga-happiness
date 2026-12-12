package app.mangahappiness.domain.models.proxies

import java.net.URI
import java.net.URISyntaxException
import java.util.Locale

data class ProxyEndpoint(
    val host: String,
    val port: Int,
) {
    init {
        val authority = if (':' in host && !host.startsWith("[")) "[$host]" else host
        val parsed = parseUri("http://$authority:$port")
        if (!isEndpoint(parsed) || parsed.host.removeSurrounding("[", "]") != host || parsed.port != port) {
            throw InvalidProxyAddress()
        }
    }

    companion object {
        fun parse(address: String): ProxyEndpoint {
            val uri = parseUri(address)
            if (!isEndpoint(uri)) throw InvalidProxyAddress()
            return ProxyEndpoint(uri.host.removeSurrounding("[", "]").lowercase(Locale.ROOT), uri.port)
        }

        private fun isEndpoint(uri: URI): Boolean =
            uri.scheme.equals("http", ignoreCase = true) &&
                !uri.host.isNullOrEmpty() &&
                '%' !in uri.host &&
                uri.port in 1..65535 &&
                uri.rawPath.isNullOrEmpty() &&
                uri.rawQuery == null &&
                uri.rawFragment == null &&
                uri.rawUserInfo == null

        private fun parseUri(address: String): URI =
            try {
                URI(address)
            } catch (_: URISyntaxException) {
                throw InvalidProxyAddress()
            }
    }
}
