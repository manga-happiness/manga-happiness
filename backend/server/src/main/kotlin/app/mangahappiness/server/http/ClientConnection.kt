package app.mangahappiness.server.http

import io.ktor.server.application.ApplicationCall
import java.net.Inet6Address
import java.net.InetAddress

/**
 * Whether the connection itself comes from a loopback, private or link-local address, the only
 * places a reverse proxy in front of the server connects from (the host, the Docker network). Only
 * such a connection may tell the client's address and scheme through `X-Forwarded-For` and
 * `X-Forwarded-Proto`; nothing is configured, and without a proxy nothing changes.
 */
internal fun trustsForwarding(remoteAddress: String): Boolean {
    val address = ipLiteral(remoteAddress) ?: return false
    return address.isLoopbackAddress ||
        address.isSiteLocalAddress ||
        address.isLinkLocalAddress ||
        (address is Inet6Address && (address.address[0].toInt() and 0xFE) == 0xFC)
}

/**
 * The effective client address: the last `X-Forwarded-For` value (the one the nearest proxy wrote,
 * whether it replaced or appended to the client's value) on a [trusted][trustsForwarding]
 * connection, the connection's own address otherwise. A value that is no IP address counts as
 * absent. Forging it only escapes the per-address sign-in count; nothing else relies on it.
 */
fun ApplicationCall.clientAddress(): String = effectiveAddress(request.local.remoteAddress, request.headers.getAll("X-Forwarded-For"))

/**
 * Whether the request reached the server over HTTPS: the connection's scheme, or the last
 * `X-Forwarded-Proto` value on a [trusted][trustsForwarding] connection. It decides `Secure` cookies
 * and HSTS; forging it only keeps those cookies from the forger's own browser.
 */
fun ApplicationCall.isHttps(): Boolean =
    effectiveHttps(request.local.scheme, request.local.remoteAddress, request.headers.getAll("X-Forwarded-Proto"))

internal fun effectiveAddress(
    remoteAddress: String,
    forwardedFor: List<String>?,
): String {
    if (!trustsForwarding(remoteAddress)) return remoteAddress
    val forwarded = last(forwardedFor)?.removePrefix("[")?.removeSuffix("]")
    return forwarded?.takeIf { ipLiteral(it) != null } ?: remoteAddress
}

internal fun effectiveHttps(
    scheme: String,
    remoteAddress: String,
    forwardedProto: List<String>?,
): Boolean {
    if (scheme.equals("https", ignoreCase = true)) return true
    return trustsForwarding(remoteAddress) && last(forwardedProto).equals("https", ignoreCase = true)
}

/** The last value of a list header, over repeated headers and comma-separated values. */
private fun last(values: List<String>?): String? =
    values
        ?.lastOrNull()
        ?.substringAfterLast(',')
        ?.trim()
        ?.takeIf(String::isNotEmpty)

/** [value] as an IP address when it is a literal one (brackets allowed for IPv6), never a name to resolve. */
private fun ipLiteral(value: String): InetAddress? {
    val literal = value.trim().removePrefix("[").removeSuffix("]")
    if (literal.isEmpty() || literal.length > 45) return null
    return runCatching { InetAddress.ofLiteral(literal) }.getOrNull()
}
