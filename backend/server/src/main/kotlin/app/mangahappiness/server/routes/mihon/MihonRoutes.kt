package app.mangahappiness.server.routes.mihon

import app.mangahappiness.application.MihonFailure
import app.mangahappiness.application.models.MihonCatalogWork
import app.mangahappiness.application.models.MihonExportItem
import app.mangahappiness.application.models.MihonImportView
import app.mangahappiness.domain.models.mihon.MihonImportKind
import app.mangahappiness.domain.models.mihon.MihonImportWork
import app.mangahappiness.server.http.CacheControls
import app.mangahappiness.server.http.blocking
import app.mangahappiness.server.http.components
import app.mangahappiness.server.http.pathParameter
import app.mangahappiness.server.http.query
import app.mangahappiness.server.http.receiveJson
import app.mangahappiness.server.http.respondFresh
import app.mangahappiness.server.http.respondJson
import app.mangahappiness.server.http.respondNoContent
import app.mangahappiness.server.http.respondStream
import app.mangahappiness.server.http.session
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.plugins.statuspages.StatusPagesConfig
import io.ktor.server.request.receiveChannel
import io.ktor.server.routing.Route
import io.ktor.server.routing.application
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.route
import io.ktor.utils.io.jvm.javaio.toInputStream
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import java.io.IOException
import java.io.PipedInputStream
import java.io.PipedOutputStream

/**
 * Mihon backups. `/api/mihon/personal` (every role) imports into the caller's own collection and
 * `/api/mihon/export` exports it; `/api/mihon/server` (curators and administrators, see
 * `RoutePolicy`) imports into the shared catalog. Every session belongs to the caller and its kind:
 * another account's or another kind's session is not found. The backup arrives as the raw request
 * body; the export is generated on demand, streamed and never stored.
 */
fun Route.mihonRoutes() {
    val imports = application.components.mihon.imports
    val export = application.components.mihon.export

    fun ApplicationCall.user(): String = session().user.id

    fun Route.sessions(kind: MihonImportKind) {
        get("/current") {
            val user = call.user()
            val current = call.blocking { imports.current(user, kind) }
            if (current == null) call.respondNoContent(CacheControls.NO_STORE) else call.respondFresh(MihonSessionResponse.of(current))
        }
        post {
            val user = call.user()
            val input = call.receiveChannel().toInputStream()
            val started = call.blocking { imports.start(user, kind, input) }
            call.respondJson(MihonSessionResponse.of(started), HttpStatusCode.Created, CacheControls.NO_STORE)
        }
        get("/{sessionId}") {
            val user = call.user()
            val id = call.pathParameter("sessionId")
            call.respondFresh(MihonSessionResponse.of(call.blocking { imports.session(user, kind, id) }))
        }
        post("/{sessionId}/works/{key}/target") {
            val user = call.user()
            val id = call.pathParameter("sessionId")
            val key = call.pathParameter("key").toIntOrNull() ?: throw MihonFailure(MihonFailure.WORK_NOT_FOUND)
            val body = call.receiveJson<MihonTargetRequest>()
            val view = call.blocking { imports.choose(user, kind, id, key, body.libraryId, body.sourceId, body.mangaId) }
            call.respondFresh(MihonSessionResponse.of(view))
        }
        post("/{sessionId}/works/{key}/skip") {
            val user = call.user()
            val id = call.pathParameter("sessionId")
            val key = call.pathParameter("key").toIntOrNull() ?: throw MihonFailure(MihonFailure.WORK_NOT_FOUND)
            val body = call.receiveJson<MihonSkipRequest>()
            call.respondFresh(MihonSessionResponse.of(call.blocking { imports.skip(user, kind, id, key, body.skipped) }))
        }
        post("/{sessionId}/resolve") {
            val user = call.user()
            val id = call.pathParameter("sessionId")
            call.respondFresh(MihonSessionResponse.of(call.blocking { imports.resolveAgain(user, kind, id) }))
        }
        post("/{sessionId}/confirm") {
            val user = call.user()
            val id = call.pathParameter("sessionId")
            call.respondFresh(MihonSessionResponse.of(call.blocking { imports.confirm(user, kind, id) }))
        }
        post("/{sessionId}/discard") {
            val user = call.user()
            val id = call.pathParameter("sessionId")
            val analysisOnly = call.query("analysisOnly") == "true"
            call.blocking { imports.discard(user, kind, id, analysisOnly) }
            call.respondNoContent(CacheControls.NO_STORE)
        }
    }

    route("/api/mihon/personal") {
        sessions(MihonImportKind.PERSONAL)
        get("/catalog") {
            val query = call.query("query").orEmpty()
            val source = call.query("source")?.takeIf { it.isNotBlank() }
            call.respondFresh(call.blocking { imports.catalog(query, source) }.map(MihonCatalogResponse::of))
        }
        post("/{sessionId}/works/{key}/links/{provider}/skip") {
            val user = call.user()
            val id = call.pathParameter("sessionId")
            val key = call.pathParameter("key").toIntOrNull() ?: throw MihonFailure(MihonFailure.WORK_NOT_FOUND)
            val provider = call.pathParameter("provider")
            val body = call.receiveJson<MihonSkipRequest>()
            call.respondFresh(MihonSessionResponse.of(call.blocking { imports.skipLink(user, id, key, provider, body.skipped) }))
        }
        post("/{sessionId}/credentials/{provider}/validate") {
            val user = call.user()
            val id = call.pathParameter("sessionId")
            val provider = call.pathParameter("provider")
            call.respondFresh(MihonSessionResponse.of(call.blocking { imports.validateCredential(user, id, provider) }))
        }
        post("/{sessionId}/credentials/{provider}/accept") {
            val user = call.user()
            val id = call.pathParameter("sessionId")
            val provider = call.pathParameter("provider")
            call.respondFresh(MihonSessionResponse.of(call.blocking { imports.acceptCredential(user, id, provider) }))
        }
        post("/{sessionId}/links/apply") {
            val user = call.user()
            val id = call.pathParameter("sessionId")
            call.respondFresh(MihonSessionResponse.of(call.blocking { imports.applyPendingLinks(user, id) }))
        }
    }

    route("/api/mihon/server") {
        sessions(MihonImportKind.SERVER)
        post("/{sessionId}/offers/{offerId}/install") {
            val user = call.user()
            val id = call.pathParameter("sessionId")
            val offerId = call.pathParameter("offerId")
            call.respondFresh(MihonInstallResponse(call.blocking { imports.install(user, id, offerId) }))
        }
    }

    route("/api/mihon/export") {
        get {
            val user = call.user()
            call.respondFresh(call.blocking { export.preview(user) }.map(MihonExportItemResponse::of))
        }
        get("/file") {
            val user = call.user()
            val input = PipedInputStream(PIPE_BYTES)
            val output = PipedOutputStream(input)
            call.response.headers.append(HttpHeaders.CacheControl, CacheControls.NO_STORE)
            call.response.headers.append(HttpHeaders.ContentDisposition, "attachment; filename=\"manga-happiness.tachibk\"")
            coroutineScope {
                launch(call.components.blocking) {
                    try {
                        output.use { export.export(user, it) }
                    } catch (_: IOException) {
                        // The client left; the reader side is already closed.
                    }
                }
                call.respondStream("application/octet-stream", null, input)
            }
        }
    }
}

fun StatusPagesConfig.mihonErrors() {
    exception<MihonFailure> { call, error ->
        val status =
            when (error.code) {
                MihonFailure.SESSION_NOT_FOUND, MihonFailure.WORK_NOT_FOUND, MihonFailure.TARGET_NOT_FOUND,
                MihonFailure.CREDENTIAL_NOT_FOUND,
                -> HttpStatusCode.NotFound

                MihonFailure.FILE_TOO_LARGE -> HttpStatusCode.PayloadTooLarge

                MihonFailure.SESSION_ACTIVE, MihonFailure.INVALID_STATE, MihonFailure.CONVERSION_RUNNING,
                MihonFailure.UNRESOLVED_WORKS,
                -> HttpStatusCode.Conflict

                MihonFailure.OFFER_NOT_IN_SESSION -> HttpStatusCode.Forbidden

                else -> HttpStatusCode.BadRequest
            }
        call.respondJson(MihonError(error.code), status, CacheControls.NO_STORE)
    }
}

private const val PIPE_BYTES = 64 * 1024

@Serializable
private data class MihonError(
    val code: String,
)

@Serializable
private data class MihonTargetRequest(
    val libraryId: String? = null,
    val sourceId: String? = null,
    val mangaId: String? = null,
)

@Serializable
private data class MihonSkipRequest(
    val skipped: Boolean,
)

@Serializable
private data class MihonInstallResponse(
    val operationId: String,
)

@Serializable
private data class MihonSourceResponse(
    val upstreamId: String,
    val name: String,
    val state: String,
    val sourceId: String?,
    val candidates: List<String>,
    val offers: List<MihonOfferResponse>,
)

@Serializable
private data class MihonOfferResponse(
    val offerId: String,
    val repositoryId: String,
    val sourceId: String,
    val name: String,
    val version: String,
)

@Serializable
private data class MihonLinkResponse(
    val provider: String,
    val remoteId: String,
    val remoteUrl: String?,
    val remoteTitle: String,
    val state: String,
)

@Serializable
private data class MihonTargetResponse(
    val sourceId: String,
    val mangaId: String,
    val libraryId: String?,
    val title: String?,
)

@Serializable
private data class MihonResultResponse(
    val chaptersApplied: Int,
    val chaptersUnmatched: Int,
    val categoriesAdded: Int,
    val admitted: Boolean,
    val error: String?,
)

@Serializable
private data class MihonWorkResponse(
    val key: Int,
    val upstreamSource: String,
    val title: String,
    val state: String,
    val reason: String?,
    val target: MihonTargetResponse?,
    val manual: Boolean,
    val categories: List<String>,
    val chapters: Int,
    val chaptersRead: Int,
    val links: List<MihonLinkResponse>,
    val result: MihonResultResponse?,
) {
    companion object {
        fun of(work: MihonImportWork) =
            MihonWorkResponse(
                work.key,
                work.upstreamSource,
                work.title,
                work.state.name,
                work.reason?.name,
                work.target?.let { MihonTargetResponse(it.sourceId, it.mangaId, it.libraryId, it.title) },
                work.manual,
                work.categories,
                work.chapters.size,
                work.chapters.count { it.read },
                work.links.map { MihonLinkResponse(it.provider, it.remoteId, it.remoteUrl, it.remoteTitle, it.state.name) },
                work.result?.let {
                    MihonResultResponse(
                        it.chaptersApplied,
                        it.chaptersUnmatched,
                        it.categoriesAdded,
                        it.admitted,
                        it.error,
                    )
                },
            )
    }
}

@Serializable
private data class MihonCredentialResponse(
    val provider: String,
    val state: String,
    val accountName: String?,
)

@Serializable
private data class MihonSessionResponse(
    val id: String,
    val kind: String,
    val state: String,
    val createdAt: Long,
    val updatedAt: Long,
    val expiresAt: Long,
    val ignored: Map<String, Int>,
    val sources: List<MihonSourceResponse>,
    val works: List<MihonWorkResponse>,
    val credentials: List<MihonCredentialResponse>,
) {
    companion object {
        fun of(view: MihonImportView) =
            MihonSessionResponse(
                view.session.id,
                view.session.kind.wire,
                view.session.state.name,
                view.session.createdAt,
                view.session.updatedAt,
                view.session.expiresAt,
                view.session.ignored,
                view.session.sources.map { source ->
                    MihonSourceResponse(
                        source.upstreamId,
                        source.name,
                        source.state.name,
                        source.sourceId,
                        source.candidates,
                        source.offers.map { MihonOfferResponse(it.offerId, it.repositoryId, it.sourceId, it.name, it.version) },
                    )
                },
                view.works.map(MihonWorkResponse::of),
                view.credentials.map { MihonCredentialResponse(it.provider, it.state.name, it.accountName) },
            )
    }
}

@Serializable
private data class MihonCatalogResponse(
    val libraryId: String,
    val sourceId: String,
    val mangaId: String,
    val title: String,
    val nsfw: Boolean,
    val coverUrl: String?,
    val url: String?,
) {
    companion object {
        fun of(work: MihonCatalogWork) =
            MihonCatalogResponse(work.libraryId, work.sourceId, work.mangaId, work.title, work.nsfw, work.coverUrl, work.url)
    }
}

@Serializable
private data class MihonExportItemResponse(
    val libraryId: String,
    val title: String,
    val sourceId: String?,
    val exportable: Boolean,
    val reason: String?,
    val chaptersOmitted: Int,
) {
    companion object {
        fun of(item: MihonExportItem) =
            MihonExportItemResponse(item.libraryId, item.title, item.sourceId, item.exportable, item.reason, item.chaptersOmitted)
    }
}
