package app.mangahappiness.server.routes.web

import app.mangahappiness.server.http.applicationPath
import app.mangahappiness.server.http.blocking
import app.mangahappiness.server.http.components
import app.mangahappiness.server.http.respondJson
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.OutgoingContent
import io.ktor.http.decodeURLPart
import io.ktor.server.application.ApplicationCall
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.application
import io.ktor.server.routing.get
import io.ktor.utils.io.ByteReadChannel
import io.ktor.utils.io.ClosedByteChannelException
import io.ktor.utils.io.writeFully
import io.ktor.utils.io.writer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.serialization.Serializable

fun Route.spaRoutes() {
    val components = application.components
    val files = StaticFiles(components.settings.string("manga.static-directory", ""))
    // Under a deployment prefix the index carries it in its `<base href>`; at the root it is served as built.
    val prefixedIndex = components.basePath.takeUnless { it.isRoot }?.let { PrefixedIndex(files, it.prefix) }

    suspend fun ApplicationCall.serve(index: Boolean = false) {
        val requested = runCatching { applicationPath().decodeURLPart() }.getOrNull()
        if (requested == null || (!safeStaticPath(requested) && requested != "/")) return respond(HttpStatusCode.NotFound)
        val path = if (index) PrefixedIndex.INDEX else requested
        val accepted = request.headers.getAll(HttpHeaders.AcceptEncoding)?.joinToString(",")
        val representation =
            blocking {
                if (prefixedIndex != null && path == PrefixedIndex.INDEX) prefixedIndex.resolve() else files.resolve(path, accepted)
            } ?: return respond(HttpStatusCode.NotFound)
        response.headers.append(HttpHeaders.ETag, representation.etag)
        response.headers.append(HttpHeaders.CacheControl, staticCacheControl(path))
        if (representation.variesByEncoding) response.headers.append(HttpHeaders.Vary, HttpHeaders.AcceptEncoding)
        if (staticTagMatches(request.headers.getAll(HttpHeaders.IfNoneMatch)?.joinToString(","), representation.etag)) {
            return respond(HttpStatusCode.NotModified)
        }
        representation.encoding?.let { response.headers.append(HttpHeaders.ContentEncoding, it) }
        val scope = CoroutineScope(currentCoroutineContext())
        val dispatcher = components.blocking
        val content =
            object : OutgoingContent.ReadChannelContent() {
                override val contentLength = representation.length
                override val contentType = staticContentType(path)

                override fun readFrom(): ByteReadChannel =
                    scope
                        .writer(dispatcher) {
                            representation.open().use { stream ->
                                val buffer = ByteArray(64 * 1024)
                                while (true) {
                                    val count = stream.read(buffer)
                                    if (count == -1) break
                                    channel.writeFully(buffer, 0, count)
                                }
                            }
                        }.channel
            }
        try {
            respond(content)
        } catch (error: ClosedByteChannelException) {
            // CIO may report the client's disconnect as a closed response channel.
            if (!response.isCommitted) throw error
        }
    }

    SPA_PATHS.forEach { path -> get(path) { call.serve(index = true) } }
    get("{path...}") { call.serve() }
}

fun Route.healthRoutes() {
    get("/api/health") { call.respondJson(Health("ok")) }
}

/** The paths of the Angular application, answered with its `index.html` after refresh or direct links. */
internal val SPA_PATHS =
    listOf(
        "/",
        "/downloads",
        "/my-library",
        "/history",
        "/updates",
        "/my-categories",
        "/server-library",
        "/my-library/mihon/import",
        "/my-library/mihon/export",
        "/server-library/mihon/import",
        "/server-categories",
        "/manga/{sourceId}/{libraryId}",
        "/search",
        "/search/{sourceId}/{mangaId}",
        "/sources",
        "/sources/installed",
        "/sources/repositories",
        "/sources/search",
        "/settings",
        "/library-update-errors",
        "/interventions",
        "/interventions/{id}",
        "/interventions/{id}/browser",
        "/login",
        "/setup",
        "/account",
        "/preferences",
        "/trackers/callback/{provider}",
        "/read/{sourceId}/{mangaId}/{chapterId}",
        "/users",
        "/logs",
        "/import/chapters",
        "/import/chapters/{id}",
        "/runtime-incompatible",
        "/restore",
    )

@Serializable
private data class Health(
    val status: String,
)
