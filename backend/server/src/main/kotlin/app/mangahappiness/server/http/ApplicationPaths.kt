package app.mangahappiness.server.http

import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.decodeURLPart
import io.ktor.http.encodeURLPathPart
import io.ktor.server.application.ApplicationCall
import io.ktor.server.application.createApplicationPlugin
import io.ktor.server.plugins.BadRequestException
import io.ktor.server.request.httpMethod
import io.ktor.server.request.path
import io.ktor.server.response.respondBytes
import io.ktor.util.AttributeKey

/**
 * The segments of a raw request path exactly as Ktor routing compares them (its `SegmentedPath`):
 * the empty segments of repeated slashes are dropped, except one trailing empty segment when the
 * path ends with `/`, and each segment is percent-decoded on its own, so an encoded `/` stays inside
 * its segment. Invalid encoding is a [BadRequestException], as in routing. Authorization, the
 * deployment prefix and every path comparison use these segments, never the raw text, so a path
 * spelled with `//` or `%61` needs exactly what the route it reaches needs.
 */
fun routingSegments(rawPath: String): List<String> {
    if (rawPath.isEmpty() || rawPath == "/") return emptyList()
    val segments =
        rawPath.split('/').filter(String::isNotEmpty).map { segment ->
            try {
                segment.decodeURLPart()
            } catch (cause: Exception) {
                throw BadRequestException("Invalid path encoding", cause)
            }
        }
    return if (rawPath.endsWith('/')) segments + "" else segments
}

/** The path of [segments], each one encoded again with its `/` as `%2F`; [routingSegments] reads it back. */
fun pathOf(segments: List<String>): String = "/" + segments.joinToString("/") { it.encodeURLPathPart().replace("/", "%2F") }

private val ApplicationSegmentsKey = AttributeKey<List<String>>("ApplicationSegments")

/**
 * The [routingSegments] of the request below the deployment prefix (`api`, `health` for
 * `/exemplo/api/health`). Outside the prefix they are the whole path; [BasePathGate] answers those
 * requests before anything else reads them.
 */
fun ApplicationCall.applicationSegments(): List<String> =
    attributes.getOrNull(ApplicationSegmentsKey) ?: run {
        val segments = routingSegments(request.path())
        (components.basePath.strip(segments) ?: segments).also { attributes.put(ApplicationSegmentsKey, it) }
    }

/**
 * The canonical request path below the deployment prefix (`/api/health` for `/exemplo//api/health`),
 * as [pathOf] writes the [applicationSegments]. A path with invalid encoding, which routing answers
 * with `400`, is given as received. Only this helper and the 5xx log read the raw path.
 */
fun ApplicationCall.applicationPath(): String = runCatching { pathOf(applicationSegments()) }.getOrElse { request.path() }

/** The raw request path as received, prefix included and without the query string; only for logs. */
internal fun ApplicationCall.receivedPath(): String = request.path()

/**
 * With a deployment prefix, answers `404` without a body outside it and redirects a `GET` or `HEAD`
 * of the bare prefix to its trailing slash (`301`, relative `Location`, query kept). At the root it
 * does nothing. The prefix is compared in [routingSegments], as routing compares it.
 */
val BasePathGate =
    createApplicationPlugin("BasePathGate") {
        val basePath = application.components.basePath
        if (basePath.isRoot) return@createApplicationPlugin
        onCall { call ->
            val segments = routingSegments(call.request.path())
            if (basePath.strip(segments) != null) return@onCall
            val method = call.request.httpMethod.value
            if (basePath.isBare(segments) && (method == "GET" || method == "HEAD")) {
                val query =
                    call.request.local.uri
                        .substringAfter('?', "")
                call.rawHeader(HttpHeaders.Location, "${basePath.prefix}/${if (query.isEmpty()) "" else "?$query"}")
                return@onCall call.respondBytes(ByteArray(0), status = HttpStatusCode.MovedPermanently)
            }
            call.respondBytes(ByteArray(0), status = HttpStatusCode.NotFound)
        }
    }
