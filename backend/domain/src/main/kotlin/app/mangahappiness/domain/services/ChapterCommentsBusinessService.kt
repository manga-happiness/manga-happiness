package app.mangahappiness.domain.services

import java.net.URI
import java.net.URISyntaxException

/**
 * Public address of a chapter on the source site: its discussion or its thumbnail. Only an absolute
 * HTTP(S) URL with a host and without embedded credentials, whitespace or control characters is kept;
 * any other value drops just the link and never the chapter.
 */
object ChapterCommentsBusinessService {
    private const val MAX_LENGTH = 8192
    private val scheme = Regex("^https?://")

    fun publicUrl(value: String?): String? {
        if (value == null || value.length > MAX_LENGTH || !scheme.containsMatchIn(value)) return null
        if (value.any { it.isWhitespace() || it.isISOControl() }) return null
        val uri =
            try {
                URI(value)
            } catch (_: URISyntaxException) {
                return null
            }
        if (uri.scheme !in setOf("http", "https") || uri.host.isNullOrEmpty()) return null
        if (uri.rawUserInfo != null || uri.rawAuthority?.contains('@') == true) return null
        return value
    }
}
