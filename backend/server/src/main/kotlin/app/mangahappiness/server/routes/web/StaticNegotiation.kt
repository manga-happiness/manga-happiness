package app.mangahappiness.server.routes.web

import app.mangahappiness.server.http.CacheControls

private val qualityValue = Regex("(?:0(?:\\.[0-9]{0,3})?|1(?:\\.0{0,3})?)")

internal fun staticEncoding(
    acceptEncoding: String?,
    available: Set<String>,
): String? {
    val qualities =
        acceptEncoding.orEmpty().split(',').associate { entry ->
            val token = entry.substringBefore(';').trim().lowercase()
            val parameter = entry.substringAfter(';', "").trim()
            val quality = parameter.substringAfter('=', "").trim()
            val accepted =
                when {
                    ';' !in entry -> {
                        true
                    }

                    parameter.substringBefore('=').trim().equals("q", ignoreCase = true) && qualityValue.matches(quality) -> {
                        quality.toDouble() > 0.0
                    }

                    else -> {
                        false
                    }
                }
            token to accepted
        }
    return listOf("br", "gzip").firstOrNull { it in available && (qualities[it] ?: qualities["*"] ?: false) }
}

internal fun staticTagMatches(
    ifNoneMatch: String?,
    etag: String,
): Boolean {
    if (ifNoneMatch == null) return false

    fun matches(value: String): Boolean = value.trim().let { it == "*" || it.removePrefix("W/") == etag }

    var quoted = false
    var start = 0
    ifNoneMatch.forEachIndexed { index, char ->
        when (char) {
            '"' -> {
                quoted = !quoted
            }

            ',' -> {
                if (!quoted) {
                    if (matches(ifNoneMatch.substring(start, index))) return true
                    start = index + 1
                }
            }
        }
    }
    return !quoted && matches(ifNoneMatch.substring(start))
}

internal fun staticCacheControl(path: String): String {
    val relative = path.removePrefix("/")
    val rootBundle = '/' !in relative && relative.substringAfterLast('.', "").lowercase() in setOf("js", "mjs", "css")
    return if (rootBundle || relative.startsWith("media/")) CacheControls.IMMUTABLE else CacheControls.NO_CACHE
}
