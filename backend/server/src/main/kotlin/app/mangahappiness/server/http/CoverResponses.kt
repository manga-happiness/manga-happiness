package app.mangahappiness.server.http

import app.mangahappiness.application.models.CoverContent
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.response.respond

/**
 * Stored library covers are validated by content (`ETag` + `no-cache`, `304` when unchanged); covers
 * obtained from the source without a stored copy are never cached.
 */
suspend fun ApplicationCall.respondCover(content: CoverContent) {
    val sha256 = content.sha256
    if (sha256 == null) {
        response.headers.append(HttpHeaders.CacheControl, CacheControls.NO_STORE)
        response.headers.append("X-Content-Type-Options", "nosniff")
        return respondStream(content.contentType, content.length, blocking { content.open() })
    }
    val etag = "\"$sha256\""
    response.headers.append(HttpHeaders.ETag, etag)
    response.headers.append(HttpHeaders.CacheControl, CacheControls.NO_CACHE_PRIVATE)
    val ifNoneMatch = request.headers[HttpHeaders.IfNoneMatch]
    if (ifNoneMatch != null && ifNoneMatch.split(',').any { it.trim().removePrefix("W/") == etag || it.trim() == "*" }) {
        return respond(HttpStatusCode.NotModified)
    }
    response.headers.append("X-Content-Type-Options", "nosniff")
    respondStream(content.contentType, content.length, blocking { content.open() })
}
