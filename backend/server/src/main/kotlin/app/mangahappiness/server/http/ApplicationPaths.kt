package app.mangahappiness.server.http

import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.application.createApplicationPlugin
import io.ktor.server.request.httpMethod
import io.ktor.server.request.path
import io.ktor.server.response.respondBytes

/**
 * The request path below the deployment prefix, as every route, policy and plugin compares it
 * (`/api/health` for `/exemplo/api/health`). [BasePathGate] answers requests outside the prefix
 * before anything else reads this path. Only this helper and the 5xx log read the raw path.
 */
fun ApplicationCall.applicationPath(): String {
    val raw = request.path()
    return components.basePath.strip(raw) ?: raw
}

/** The raw request path as received, prefix included and without the query string; only for logs. */
internal fun ApplicationCall.receivedPath(): String = request.path()

/**
 * With a deployment prefix, answers `404` without a body outside it and redirects a `GET` or `HEAD`
 * of the bare prefix to its trailing slash (`301`, relative `Location`, query kept). At the root it
 * does nothing.
 */
val BasePathGate =
    createApplicationPlugin("BasePathGate") {
        val basePath = application.components.basePath
        if (basePath.isRoot) return@createApplicationPlugin
        onCall { call ->
            val raw = call.request.path()
            if (basePath.strip(raw) != null) return@onCall
            val method = call.request.httpMethod.value
            if (basePath.isBare(raw) && (method == "GET" || method == "HEAD")) {
                val query =
                    call.request.local.uri
                        .substringAfter('?', "")
                call.rawHeader(HttpHeaders.Location, "${basePath.prefix}/${if (query.isEmpty()) "" else "?$query"}")
                return@onCall call.respondBytes(ByteArray(0), status = HttpStatusCode.MovedPermanently)
            }
            call.respondBytes(ByteArray(0), status = HttpStatusCode.NotFound)
        }
    }
