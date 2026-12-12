package app.mangahappiness.infrastructure.distribution

import java.io.ByteArrayOutputStream
import java.net.IDN
import java.net.Inet4Address
import java.net.InetAddress
import java.util.Locale

/**
 * An http(s) URL in the canonical form repositories have always been stored and compared in: the
 * WHATWG-style parsing of OkHttp's `HttpUrl` (lowercase scheme and host, IDNA host, default port
 * omitted, dot segments resolved, unsafe path and query characters percent-encoded, existing
 * escapes kept). Only the parts the distribution reads are kept; [hasCredentials] and
 * [hasFragment] report the rejected parts.
 */
internal class DistributionUrl private constructor(
    val scheme: String,
    val hasCredentials: Boolean,
    val host: String,
    val port: Int,
    private val pathSegments: List<String>,
    private val query: String?,
    val hasFragment: Boolean,
) {
    val encodedPath: String get() = pathSegments.joinToString("/", prefix = "/")

    /** The canonical URL; credentials and fragments are never part of a URL the distribution keeps. */
    override fun toString(): String =
        buildString {
            append(scheme).append("://")
            if (':' in host) append('[').append(host).append(']') else append(host)
            if (port != defaultPort(scheme)) append(':').append(port)
            append(encodedPath)
            if (query != null) append('?').append(query)
        }

    companion object {
        /** Parses [input], relative to [base] when given; null when it is not an http(s) URL. */
        fun parse(
            input: String,
            base: DistributionUrl? = null,
        ): DistributionUrl? =
            try {
                Parser(input, base).parse()
            } catch (_: IllegalArgumentException) {
                null
            }

        private fun defaultPort(scheme: String): Int = if (scheme == "https") 443 else 80

        private const val PATH_SEGMENT_ENCODE_SET = " \"<>^`{}|/\\?#"
        private const val QUERY_ENCODE_SET = " \"'<>#"
        private const val ASCII_WHITESPACE = "\t\n\u000c\r "
        private const val INVALID_HOST_CHARACTERS = " #%/:?@[\\]"
        private val HEX = "0123456789ABCDEF".toCharArray()
    }

    private class Parser(
        private val input: String,
        private val base: DistributionUrl?,
    ) {
        private var hasCredentials = false
        private var host = ""
        private var port = -1
        private val segments = mutableListOf("")
        private var query: String? = null

        fun parse(): DistributionUrl {
            var pos = input.indexOfFirst { it !in ASCII_WHITESPACE }.let { if (it == -1) input.length else it }
            val limit = (input.indexOfLast { it !in ASCII_WHITESPACE } + 1).coerceAtLeast(pos)
            val scheme: String
            if (schemeDelimiter(pos, limit) != -1) {
                if (input.startsWith("https:", pos, ignoreCase = true)) {
                    scheme = "https"
                    pos += 6
                } else if (input.startsWith("http:", pos, ignoreCase = true)) {
                    scheme = "http"
                    pos += 5
                } else {
                    throw IllegalArgumentException("Expected an http or https URL")
                }
            } else {
                scheme = base?.scheme ?: throw IllegalArgumentException("Expected an http or https URL")
            }
            var slashCount = 0
            while (pos + slashCount < limit && input[pos + slashCount].let { it == '/' || it == '\\' }) slashCount++
            if (slashCount >= 2 || base == null || base.scheme != scheme) {
                pos = authority(pos + slashCount, limit, scheme)
            } else {
                hasCredentials = base.hasCredentials
                host = base.host
                port = base.port
                segments.clear()
                segments.addAll(base.pathSegments)
                if (pos == limit || input[pos] == '#') query = base.query
            }
            val pathEnd = delimiter("?#", pos, limit)
            resolvePath(pos, pathEnd)
            pos = pathEnd
            if (pos < limit && input[pos] == '?') {
                val queryEnd = delimiter("#", pos, limit)
                query = canonicalize(pos + 1, queryEnd, QUERY_ENCODE_SET, plusIsSpace = true)
                pos = queryEnd
            }
            val hasFragment = pos < limit && input[pos] == '#'
            return DistributionUrl(scheme, hasCredentials, host, port, segments.toList(), query, hasFragment)
        }

        private fun schemeDelimiter(
            pos: Int,
            limit: Int,
        ): Int {
            if (limit - pos < 2) return -1
            if (input[pos] !in 'a'..'z' && input[pos] !in 'A'..'Z') return -1
            for (i in pos + 1 until limit) {
                val c = input[i]
                when {
                    c in 'a'..'z' || c in 'A'..'Z' || c in '0'..'9' || c == '+' || c == '-' || c == '.' -> continue
                    c == ':' -> return i
                    else -> return -1
                }
            }
            return -1
        }

        private fun authority(
            start: Int,
            limit: Int,
            scheme: String,
        ): Int {
            var pos = start
            var username: String? = null
            var password: String? = null
            while (true) {
                val end = delimiter("@/\\?#", pos, limit)
                if (end != limit && input[end] == '@') {
                    if (password == null) {
                        val colon = delimiter(":", pos, end)
                        val name = canonicalize(pos, colon, PATH_SEGMENT_ENCODE_SET)
                        username = if (username != null) "$username%40$name" else name
                        if (colon != end) password = canonicalize(colon + 1, end, PATH_SEGMENT_ENCODE_SET)
                    } else {
                        password = password + "%40" + canonicalize(pos, end, PATH_SEGMENT_ENCODE_SET)
                    }
                    pos = end + 1
                } else {
                    val colon = portColon(pos, end)
                    host = canonicalHost(percentDecode(pos, colon)) ?: throw IllegalArgumentException("Invalid URL host")
                    port =
                        if (colon + 1 < end) {
                            parsePort(colon + 1, end)
                        } else {
                            defaultPort(scheme)
                        }
                    hasCredentials = !username.isNullOrEmpty() || !password.isNullOrEmpty()
                    return end
                }
            }
        }

        private fun portColon(
            pos: Int,
            limit: Int,
        ): Int {
            var i = pos
            while (i < limit) {
                when (input[i]) {
                    '[' -> while (++i < limit) if (input[i] == ']') break
                    ':' -> return i
                }
                i++
            }
            return limit
        }

        private fun parsePort(
            pos: Int,
            limit: Int,
        ): Int {
            val text = input.substring(pos, limit)
            if (text.any { it < ' ' || it >= '\u007f' || it == '%' }) throw IllegalArgumentException("Invalid URL port")
            return text.toIntOrNull()?.takeIf { it in 1..65535 } ?: throw IllegalArgumentException("Invalid URL port")
        }

        private fun resolvePath(
            start: Int,
            limit: Int,
        ) {
            var pos = start
            if (pos == limit) return
            if (input[pos] == '/' || input[pos] == '\\') {
                segments.clear()
                segments.add("")
                pos++
            } else {
                segments[segments.size - 1] = ""
            }
            var i = pos
            while (i < limit) {
                val end = delimiter("/\\", i, limit)
                val trailingSlash = end < limit
                push(canonicalize(i, end, PATH_SEGMENT_ENCODE_SET), trailingSlash)
                i = end
                if (trailingSlash) i++
            }
        }

        private fun push(
            segment: String,
            trailingSlash: Boolean,
        ) {
            if (segment == "." || segment.equals("%2e", ignoreCase = true)) return
            if (segment == ".." || segment.equals("%2e.", ignoreCase = true) || segment.equals(".%2e", ignoreCase = true) ||
                segment.equals("%2e%2e", ignoreCase = true)
            ) {
                val removed = segments.removeAt(segments.size - 1)
                if (removed.isEmpty() && segments.isNotEmpty()) segments[segments.size - 1] = "" else segments.add("")
                return
            }
            if (segments[segments.size - 1].isEmpty()) segments[segments.size - 1] = segment else segments.add(segment)
            if (trailingSlash) segments.add("")
        }

        private fun delimiter(
            delimiters: String,
            pos: Int,
            limit: Int,
        ): Int {
            for (i in pos until limit) if (input[i] in delimiters) return i
            return limit
        }

        /** Percent-encodes what [encodeSet] and controls require, keeping existing escapes and dropping tabs and line breaks. */
        private fun canonicalize(
            pos: Int,
            limit: Int,
            encodeSet: String,
            plusIsSpace: Boolean = false,
        ): String {
            val result = StringBuilder()
            var i = pos
            while (i < limit) {
                val codePoint = input.codePointAt(i)
                when {
                    codePoint == '\t'.code || codePoint == '\n'.code || codePoint == '\u000c'.code || codePoint == '\r'.code -> {}

                    codePoint == '+'.code && plusIsSpace -> {
                        result.append('+')
                    }

                    codePoint < 0x20 || codePoint >= 0x7f || codePoint.toChar() in encodeSet -> {
                        val bytes =
                            if (Character.isSurrogate(codePoint.toChar()) && Character.charCount(codePoint) == 1) {
                                byteArrayOf('?'.code.toByte())
                            } else {
                                String(Character.toChars(codePoint)).toByteArray(Charsets.UTF_8)
                            }
                        for (byte in bytes) {
                            val value = byte.toInt() and 0xff
                            result
                                .append('%')
                                .append(HEX[value shr 4])
                                .append(HEX[value and 0xf])
                        }
                    }

                    else -> {
                        result.appendCodePoint(codePoint)
                    }
                }
                i += Character.charCount(codePoint)
            }
            return result.toString()
        }

        private fun percentDecode(
            pos: Int,
            limit: Int,
        ): String {
            val bytes = ByteArrayOutputStream()
            var i = pos
            while (i < limit) {
                val codePoint = input.codePointAt(i)
                if (codePoint == '%'.code && i + 2 < limit) {
                    val high = Character.digit(input[i + 1], 16).takeIf { input[i + 1] < '\u0080' } ?: -1
                    val low = Character.digit(input[i + 2], 16).takeIf { input[i + 2] < '\u0080' } ?: -1
                    if (high != -1 && low != -1) {
                        bytes.write((high shl 4) + low)
                        i += 3
                        continue
                    }
                }
                val text =
                    if (Character.isSurrogate(codePoint.toChar()) && Character.charCount(codePoint) == 1) {
                        "?"
                    } else {
                        String(Character.toChars(codePoint))
                    }
                bytes.writeBytes(text.toByteArray(Charsets.UTF_8))
                i += Character.charCount(codePoint)
            }
            return bytes.toString(Charsets.UTF_8)
        }

        private fun canonicalHost(host: String): String? {
            if (':' in host) {
                val literal = if (host.startsWith("[") && host.endsWith("]")) host.substring(1, host.length - 1) else host
                if (literal.isEmpty() ||
                    literal.any { (it >= '\u0080') || (Character.digit(it, 16) == -1 && it != ':' && it != '.') }
                ) {
                    return null
                }
                val address =
                    try {
                        InetAddress.ofLiteral(literal)
                    } catch (_: IllegalArgumentException) {
                        return null
                    }
                return if (address is Inet4Address) address.hostAddress else ipv6(address.address)
            }
            return try {
                IDN.toASCII(host).lowercase(Locale.US).takeIf { result ->
                    result.isNotEmpty() && result.none { it <= '\u001f' || it >= '\u007f' || it in INVALID_HOST_CHARACTERS }
                }
            } catch (_: IllegalArgumentException) {
                null
            }
        }

        /** RFC 5952 text: the longest run of two or more zero groups becomes "::". */
        private fun ipv6(address: ByteArray): String {
            var longestOffset = -1
            var longestLength = 0
            var i = 0
            while (i < address.size) {
                val offset = i
                while (i < 16 && address[i].toInt() == 0 && address[i + 1].toInt() == 0) i += 2
                val length = i - offset
                if (length > longestLength && length >= 4) {
                    longestOffset = offset
                    longestLength = length
                }
                i += 2
            }
            val result = StringBuilder()
            i = 0
            while (i < address.size) {
                if (i == longestOffset) {
                    result.append(':')
                    i += longestLength
                    if (i == 16) result.append(':')
                } else {
                    if (i > 0) result.append(':')
                    result.append(Integer.toHexString((address[i].toInt() and 0xff shl 8) or (address[i + 1].toInt() and 0xff)))
                    i += 2
                }
            }
            return result.toString()
        }
    }
}
