package app.mangahappiness.server.routes.management

import app.mangahappiness.application.models.BrowserAccess
import app.mangahappiness.application.models.ChapterVerification
import app.mangahappiness.application.models.ChapterView
import app.mangahappiness.application.models.DetailsView
import app.mangahappiness.application.models.DownloadedChapterView
import app.mangahappiness.application.models.InitialCookie
import app.mangahappiness.application.models.InterventionView
import app.mangahappiness.application.models.JobView
import app.mangahappiness.application.models.LibraryPage
import app.mangahappiness.application.models.ManagementSnapshot
import app.mangahappiness.application.models.MangaView
import app.mangahappiness.application.models.OutboundProxyFailure
import app.mangahappiness.application.models.ReplacedChapterView
import app.mangahappiness.application.models.SearchView
import app.mangahappiness.application.models.SessionView
import app.mangahappiness.application.models.SourceIdentity
import app.mangahappiness.domain.models.catalog.CatalogCacheSettings
import app.mangahappiness.domain.models.catalog.CatalogPart
import app.mangahappiness.domain.models.catalog.MangaIdentity
import app.mangahappiness.domain.models.download.DownloadSettings
import app.mangahappiness.domain.models.download.JobOrigin
import app.mangahappiness.domain.models.image.ImageConversionTarget
import app.mangahappiness.domain.models.image.ImageEncoding
import app.mangahappiness.domain.models.image.ImageEncodingRuleViolation
import app.mangahappiness.domain.models.image.ImageFormat
import app.mangahappiness.domain.models.source.Choice
import app.mangahappiness.domain.models.source.SourceDescriptor
import app.mangahappiness.domain.models.source.SourceFilter
import app.mangahappiness.domain.models.source.SourcePreference
import app.mangahappiness.domain.models.user.UserRole
import app.mangahappiness.infrastructure.json.JsonValues
import app.mangahappiness.server.http.ApiJson
import app.mangahappiness.server.http.InvalidRequest
import app.mangahappiness.server.http.JSON
import app.mangahappiness.server.http.blocking
import app.mangahappiness.server.http.chapterStatusFilter
import app.mangahappiness.server.http.components
import app.mangahappiness.server.http.pathParameter
import app.mangahappiness.server.http.query
import app.mangahappiness.server.http.queryBoolean
import app.mangahappiness.server.http.queryEnum
import app.mangahappiness.server.http.queryInt
import app.mangahappiness.server.http.queryList
import app.mangahappiness.server.http.rawHeader
import app.mangahappiness.server.http.receiveJson
import app.mangahappiness.server.http.respondCover
import app.mangahappiness.server.http.respondFresh
import app.mangahappiness.server.http.respondJson
import app.mangahappiness.server.http.respondNoContent
import app.mangahappiness.server.http.session
import app.mangahappiness.server.payloads.CatalogCacheSettingsBody
import app.mangahappiness.server.payloads.DownloadSettingsBody
import app.mangahappiness.server.payloads.InterventionViewBody
import app.mangahappiness.server.payloads.JobViewBody
import app.mangahappiness.server.payloads.ManagementSnapshotBody
import app.mangahappiness.server.payloads.SessionViewBody
import app.mangahappiness.server.payloads.WorkMetadataView
import app.mangahappiness.server.payloads.encodeManagementSnapshot
import io.ktor.http.HttpHeaders
import io.ktor.server.response.respondBytes
import io.ktor.server.routing.Route
import io.ktor.server.routing.application
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.put
import kotlinx.coroutines.runInterruptible
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject

/** Sources, catalog, server library, downloads, settings and intervention access. */
fun Route.managementRoutes() {
    val components = application.components
    val management = components.library.management
    val sources = components.sources.service

    post("/api/interventions/{id}/access") {
        val id = call.pathParameter("id")
        call.respondJson(BrowserAccessBody.of(call.blocking { components.sources.browserAccess.issue(id) }))
    }
    post("/api/interventions/{id}/cancel") {
        val id = call.pathParameter("id")
        call.blocking { sources.cancelIntervention(id) }
        call.respondNoContent()
    }
    delete("/api/interventions/history") {
        call.blocking { management.clearInterventionHistory() }
        call.respondNoContent()
    }
    get("/api/sources") {
        // The search screen opens with this list: a stopped runner starts while the user types.
        call.respondJson(
            call
                .blocking {
                    if (call.session().user.role != UserRole.READER) sources.prewarm()
                    sources.sources()
                }.map(SourceDescriptorBody::of),
        )
    }
    get("/api/sources/{sourceId}/filters") {
        val sourceId = call.pathParameter("sourceId")
        call.respondJson(call.blocking { sources.filters(sourceId) }.map(SourceFilterBody::of))
    }
    get("/api/sources/{sourceId}/preferences") {
        val sourceId = call.pathParameter("sourceId")
        val body =
            call.blocking {
                SourcePreferencesBody(
                    sources.preferences(sourceId).map(SourcePreferenceBody::of),
                    JsonValues.element(sources.preferenceValues(sourceId)),
                )
            }
        call.respondJson(body)
    }
    put("/api/sources/{sourceId}/preferences") {
        val sourceId = call.pathParameter("sourceId")
        val values = call.receiveJson<JsonObject>().plainValues()
        call.respondJson(JsonValues.element(call.blocking { sources.savePreferences(sourceId, values) }))
    }
    put("/api/sessions/{sessionId}/identity") {
        val sessionId = call.pathParameter("sessionId")
        val body = call.receiveJson<JsonObject>()
        if ((body["identity"] as? JsonObject)?.containsKey("proxy") == true) {
            throw OutboundProxyFailure(OutboundProxyFailure.SESSION_IDENTITY_PROXY_UNSUPPORTED)
        }
        val request =
            try {
                ApiJson.decodeFromJsonElement(IdentityRequest.serializer(), body)
            } catch (_: SerializationException) {
                throw InvalidRequest()
            }
        val session = call.blocking { sources.configure(sessionId, request.expectedGeneration, request.identity.identity()) }
        call.respondJson(SessionViewBody.of(SessionView(session)))
    }
    post("/api/catalog/{sourceId}/search") {
        val sourceId = call.pathParameter("sourceId")
        val request = call.receiveJson<SearchRequest>()
        val filters = request.filters.plainValues()
        // Interruptible: a search still waiting in the queue leaves it when its client goes away.
        val result =
            runInterruptible(call.components.blocking) {
                management.search(sourceId, request.page, request.query, filters, request.forceRefresh, request.requestId)
            }
        call.respondJson(SearchViewBody.of(result))
    }
    post("/api/catalog/searches/{requestId}/cancel") {
        val requestId = call.pathParameter("requestId")
        call.blocking { sources.cancelSearch(requestId) }
        call.respondNoContent()
    }
    post("/api/catalog/{sourceId}/{mangaId}/details") {
        val sourceId = call.pathParameter("sourceId")
        val mangaId = call.pathParameter("mangaId")
        val forceRefresh = call.queryBoolean("forceRefresh", false)
        val part = call.queryEnum("part", CatalogPart.ALL)
        call.respondJson(
            DetailsViewBody.of(call.blocking { management.details(sourceId, mangaId, forceRefresh, part) }, call.session().user.role),
        )
    }
    get("/api/library") {
        val parameters = call.request.queryParameters
        if (listOf("q", "categories", "page", "size", "statuses", "hideNsfw").none(parameters::contains)) {
            return@get call.respondJson(call.blocking { management.library() }.map(MangaViewBody::of))
        }
        val query = call.query("q") ?: ""
        val categories = call.queryList("categories").toSet()
        val page = call.queryInt("page", 1)
        val size = call.queryInt("size", 24)
        val status = call.chapterStatusFilter()
        val hideNsfw = call.queryBoolean("hideNsfw", false)
        call.respondFresh(LibraryPageBody.of(call.blocking { management.libraryPage(query, categories, page, size, status, hideNsfw) }))
    }
    get("/api/library/{sourceId}/{mangaId}") {
        val sourceId = call.pathParameter("sourceId")
        val mangaId = call.pathParameter("mangaId")
        call.respondJson(DetailsViewBody.of(call.blocking { management.libraryEntry(sourceId, mangaId) }, call.session().user.role))
    }
    put("/api/library/{sourceId}/{mangaId}") {
        val sourceId = call.pathParameter("sourceId")
        val mangaId = call.pathParameter("mangaId")
        call.respondJson(DetailsViewBody.of(call.blocking { management.addToLibrary(sourceId, mangaId) }, call.session().user.role))
    }
    delete("/api/library/{sourceId}/{mangaId}") {
        val sourceId = call.pathParameter("sourceId")
        val mangaId = call.pathParameter("mangaId")
        call.blocking { components.library.serverWorkRemoval.remove(MangaIdentity(sourceId, mangaId)) }
        call.respondNoContent()
    }
    post("/api/library/{sourceId}/{mangaId}/details") {
        val sourceId = call.pathParameter("sourceId")
        val mangaId = call.pathParameter("mangaId")
        val forceRefresh = call.queryBoolean("forceRefresh", false)
        val part = call.queryEnum("part", CatalogPart.ALL)
        call.respondJson(
            DetailsViewBody.of(
                call.blocking {
                    management.libraryDetails(sourceId, mangaId, forceRefresh, part)
                },
                call.session().user.role,
            ),
        )
    }
    get("/api/settings/catalog-cache") {
        call.respondJson(CatalogCacheSettingsBody.of(call.blocking { sources.catalogCacheSettings() }))
    }
    put("/api/settings/catalog-cache") {
        val value = call.receiveJson<CatalogCacheSettingsBody>().settings()
        call.respondJson(CatalogCacheSettingsBody.of(call.blocking { sources.saveCatalogCacheSettings(value) }))
    }
    get("/api/library/{sourceId}/{mangaId}/cover") {
        val sourceId = call.pathParameter("sourceId")
        val mangaId = call.pathParameter("mangaId")
        call.respondCover(call.blocking { management.libraryCover(sources.libraryEntry(sourceId, mangaId).libraryId) })
    }
    get("/api/downloads/{id}/cover") {
        val id = call.pathParameter("id")
        call.respondCover(call.blocking { management.jobCover(id) })
    }
    get("/api/settings") {
        call.respondJson(DownloadSettingsBody.of(call.blocking { management.settings() }))
    }
    // A catalog chapter's thumbnail comes from the source each time and is never stored.
    get("/api/catalog/{sourceId}/{mangaId}/chapters/{chapterId}/thumbnail") {
        val sourceId = call.pathParameter("sourceId")
        val mangaId = call.pathParameter("mangaId")
        val chapterId = call.pathParameter("chapterId")
        val thumbnail = call.blocking { components.sources.chapterThumbnails.catalog(sourceId, mangaId, chapterId) }
        val bytes = call.blocking { thumbnail.open().use { it.readAllBytes() } }
        call.response.headers.append(HttpHeaders.CacheControl, "max-age=300, private")
        call.response.headers.append("X-Content-Type-Options", "nosniff")
        call.rawHeader(HttpHeaders.ContentType, thumbnail.contentType)
        call.respondBytes(bytes)
    }
    get("/api/catalog/{sourceId}/{mangaId}/cover") {
        val sourceId = call.pathParameter("sourceId")
        val mangaId = call.pathParameter("mangaId")
        val (type, bytes) = call.blocking { sources.cover(sourceId, mangaId) }
        call.response.headers.append(HttpHeaders.CacheControl, "max-age=300, private")
        call.response.headers.append("X-Content-Type-Options", "nosniff")
        call.rawHeader(HttpHeaders.ContentType, type)
        call.respondBytes(bytes)
    }
    put("/api/settings") {
        val value = call.receiveJson<DownloadSettingsBody>().settings()
        call.respondJson(DownloadSettingsBody.of(call.blocking { management.saveSettings(value) }))
    }
    post("/api/downloads") {
        val request = call.receiveJson<SubmitRequest>()
        val jobs =
            call.blocking {
                management.submit(request.sourceId, request.mangaId, request.chapterIds, request.libraryId, request.expectedBindingRevision)
            }
        call.respondJson(jobs.map(JobViewBody::of))
    }
    get("/api/downloads") {
        call.respondJson(ManagementSnapshotBody.of(call.blocking { management.snapshot() }))
    }
    // The server paginates the queue in execution order followed by terminal jobs.
    get("/api/downloads/history") {
        val page = call.queryInt("page", 1)
        val size = call.queryInt("size", HISTORY_SIZES.first())
        if (page < 1 || size !in HISTORY_SIZES) throw InvalidRequest()
        val origin = call.query("origin")?.let { value -> JobOrigin.entries.firstOrNull { it.name == value } ?: throw InvalidRequest() }
        val status = call.chapterStatusFilter()
        val hideNsfw = call.queryBoolean("hideNsfw", false)
        val history = call.blocking { management.history(page, size, origin, status, hideNsfw) }
        call.respondFresh(
            JobHistoryBody(
                history.jobs.map(JobViewBody::of),
                page,
                size,
                history.total,
                history.unfinished,
                history.completed,
                history.waiting,
                history.finished,
            ),
        )
    }
    delete("/api/downloads/history") {
        call.respondJson(ClearedHistoryBody(call.blocking { management.clearHistory() }))
    }
    post("/api/downloads/actions") {
        val body = call.receiveJson<BulkDownloadActionBody>()
        if (body.action !in setOf("pause", "resume", "cancel")) throw InvalidRequest()
        call.respondJson(BulkDownloadResultBody(call.blocking { management.bulkAction(body.action) }))
    }
    delete("/api/downloads/{id}") {
        val id = call.pathParameter("id")
        call.blocking { management.deleteJob(id) }
        call.respondNoContent()
    }
    // The downloaded chapters of a work, for the work screen; local data only.
    get("/api/downloaded-chapters") {
        val sourceId = call.query("sourceId")?.takeIf(String::isNotBlank) ?: throw InvalidRequest()
        val mangaId = call.query("mangaId")?.takeIf(String::isNotBlank) ?: throw InvalidRequest()
        val libraryOnly = call.session().user.role == UserRole.READER
        call.respondFresh(call.blocking { management.downloadedChapters(sourceId, mangaId, libraryOnly) }.map(DownloadedChapterBody::of))
    }
    // Compares every file of a downloaded chapter with its manifest's SHA-256: outputs are hashed when
    // promoted and then only here, on request.
    post("/api/downloaded-chapters/{downloadId}/verify") {
        val downloadId = call.pathParameter("downloadId")
        call.respondFresh(ChapterVerificationBody.of(call.blocking { components.downloads.chapterVerification.verify(downloadId) }))
    }
    get("/api/downloads/{id}") {
        val id = call.pathParameter("id")
        call.respondJson(JobViewBody.of(call.blocking { management.job(id) }))
    }
    post("/api/downloads/{id}/{action}") {
        val id = call.pathParameter("id")
        val action = call.pathParameter("action")
        call.respondJson(JobViewBody.of(call.blocking { management.action(id, action) }))
    }
    get("/api/runtime") {
        call.respondJson(ManagementSnapshotBody.of(call.blocking { management.refreshRuntime() }))
    }
}

/** The page sizes of the download history; the first is the default. */
private val HISTORY_SIZES = listOf(20, 50, 100)

@Serializable
private data class BulkDownloadActionBody(
    val action: String,
)

@Serializable
private data class BulkDownloadResultBody(
    val changed: Int,
)

/** A JSON object body as plain values (objects as maps, arrays as lists, integers as Long). */
private fun JsonObject.plainValues(): Map<String, Any?> = mapValues { (_, value) -> JsonValues.plain(value) }

@Serializable
private data class SearchRequest(
    val page: Int = 1,
    val query: String = "",
    val filters: JsonObject = JsonObject(emptyMap()),
    val forceRefresh: Boolean = false,
    /** Client-generated identifier used to cancel this search end to end. */
    val requestId: String? = null,
)

@Serializable
private data class SubmitRequest(
    val sourceId: String,
    val mangaId: String,
    val chapterIds: List<String>,
    val libraryId: String? = null,
    val expectedBindingRevision: Long? = null,
)

@Serializable
private data class InitialCookieBody(
    val url: String,
    val cookie: String,
) {
    override fun toString(): String = "InitialCookieBody(redacted)"
}

@Serializable
private data class SourceIdentityBody(
    /** A User-Agent of the source's own; blank or absent shares the challenge browser's again. */
    val userAgent: String? = null,
    val cookies: List<InitialCookieBody> = emptyList(),
) {
    fun identity() = SourceIdentity(userAgent?.trim()?.ifEmpty { null }, cookies.map { InitialCookie(it.url, it.cookie) })

    override fun toString(): String = "SourceIdentityBody(redacted)"
}

@Serializable
private data class IdentityRequest(
    val expectedGeneration: Long,
    val identity: SourceIdentityBody,
) {
    override fun toString(): String = "IdentityRequest(redacted)"
}

@Serializable
private data class MangaViewBody(
    val sourceId: String,
    val id: String,
    val title: String,
    val coverUrl: String?,
    val description: String?,
    val genres: List<String>,
    val url: String?,
    val inLibrary: Boolean,
    val libraryId: String?,
    val librarySourceId: String?,
    val bindingRevision: Long?,
    val categories: List<String>,
    val nsfw: Boolean,
    val nsfwClassification: String?,
) {
    companion object {
        fun of(value: MangaView) =
            MangaViewBody(
                value.sourceId,
                value.id,
                value.title,
                value.coverUrl,
                value.description,
                value.genres,
                value.url,
                value.inLibrary,
                value.libraryId,
                value.librarySourceId,
                value.bindingRevision,
                value.categories,
                value.nsfw,
                value.nsfwClassification,
            )
    }
}

@Serializable
private data class SearchViewBody(
    val items: List<MangaViewBody>,
    val page: Int,
    val hasNextPage: Boolean,
) {
    companion object {
        fun of(value: SearchView) = SearchViewBody(value.items.map(MangaViewBody::of), value.page, value.hasNextPage)
    }
}

@Serializable
private data class ReplacedChapterBody(
    val id: String,
    val name: String,
    val number: String?,
    val sourceId: String,
    val mangaId: String,
    val downloaded: Boolean,
    val availableAtSource: Boolean,
) {
    companion object {
        fun of(value: ReplacedChapterView) =
            ReplacedChapterBody(
                value.id,
                value.name,
                value.number,
                value.sourceId,
                value.mangaId,
                value.downloaded,
                value.availableAtSource,
            )
    }
}

@Serializable
private data class ChapterViewBody(
    val id: String,
    val name: String,
    val number: String?,
    val uploadedAt: String?,
    val url: String?,
    val readingOrder: Int,
    val sourceId: String?,
    val mangaId: String?,
    val downloaded: Boolean,
    val availableAtSource: Boolean,
    val replaced: List<ReplacedChapterBody>,
    val downloadedPreviousVersion: Boolean,
    val latestVersionId: String?,
    val variants: List<ReplacedChapterBody>,
    /** The downloaded chapter read for this chapter, for deleting its files. */
    val downloadId: String?,
    /** A chapter a chapter import created because the source does not list it. */
    val local: Boolean,
    /** Relative link of the chapter's thumbnail (versioned by content once stored), absent without one. */
    val thumbnailUrl: String? = null,
) {
    companion object {
        fun of(value: ChapterView) =
            ChapterViewBody(
                value.id,
                value.name,
                value.number,
                value.uploadedAt,
                value.url,
                value.readingOrder,
                value.sourceId,
                value.mangaId,
                value.downloaded,
                value.availableAtSource,
                value.replaced.map(ReplacedChapterBody::of),
                value.downloadedPreviousVersion,
                value.latestVersionId,
                value.variants.map(ReplacedChapterBody::of),
                value.downloadId,
                value.local,
                value.thumbnailUrl,
            )
    }
}

@Serializable
private data class DownloadedChapterBody(
    val downloadId: String,
    val chapterId: String,
    val chapterKey: String?,
    val listedChapterId: String,
    val previousVersion: Boolean,
) {
    companion object {
        fun of(value: DownloadedChapterView) =
            DownloadedChapterBody(value.downloadId, value.chapterId, value.chapterKey, value.listedChapterId, value.previousVersion)
    }
}

@Serializable
private data class JobHistoryBody(
    val jobs: List<JobViewBody>,
    val page: Int,
    val size: Int,
    val total: Int,
    val unfinished: Int,
    val completed: Int,
    val waiting: Int,
    val finished: Int,
)

@Serializable
private data class ClearedHistoryBody(
    val deleted: Int,
)

@Serializable
private data class DetailsViewBody(
    val manga: MangaViewBody,
    val chapters: List<ChapterViewBody>,
    val obtainedAt: Long?,
    val addedAt: Long?,
    val chaptersObtainedAt: Long?,
    val chaptersNeedRefresh: Boolean,
    val alternativeTitles: List<String>,
    /** Absent for readers and outside the library. */
    val metadata: WorkMetadataView? = null,
) {
    companion object {
        fun of(
            value: DetailsView,
            role: UserRole,
        ) = DetailsViewBody(
            MangaViewBody.of(value.manga),
            value.chapters.map(ChapterViewBody::of),
            value.obtainedAt,
            value.addedAt,
            value.chaptersObtainedAt,
            value.chaptersNeedRefresh,
            value.alternativeTitles,
            WorkMetadataView.of(value.editing, role),
        )
    }
}

@Serializable
private data class LibraryPageBody(
    val items: List<MangaViewBody>,
    val hasMore: Boolean,
    val libraryEmpty: Boolean,
    val total: Int,
) {
    companion object {
        fun of(value: LibraryPage<MangaView>) =
            LibraryPageBody(value.items.map(MangaViewBody::of), value.hasMore, value.libraryEmpty, value.total)
    }
}

@Serializable
private data class SourceDescriptorBody(
    val id: String,
    val name: String,
    val language: String,
    val version: String,
    val capabilities: Map<String, Boolean>,
    val sourceRevision: String?,
) {
    companion object {
        fun of(value: SourceDescriptor) =
            SourceDescriptorBody(value.id, value.name, value.language, value.version, value.capabilities, value.sourceRevision)
    }
}

@Serializable
private data class ChoiceBody(
    val value: String,
    val label: String,
) {
    companion object {
        fun of(value: Choice) = ChoiceBody(value.value, value.label)
    }
}

@Serializable
private data class SourceFilterBody(
    val id: String,
    val label: String,
    val type: String,
    val defaultValue: JsonElement,
    val choices: List<ChoiceBody>,
    val dynamic: Boolean,
) {
    companion object {
        fun of(value: SourceFilter) =
            SourceFilterBody(
                value.id,
                value.label,
                value.type,
                JsonValues.element(value.defaultValue),
                value.choices.map(ChoiceBody::of),
                value.dynamic,
            )
    }
}

@Serializable
private data class SourcePreferenceBody(
    val id: String,
    val label: String,
    val type: String,
    val defaultValue: JsonElement,
    val description: String?,
    val choices: List<ChoiceBody>,
) {
    companion object {
        fun of(value: SourcePreference) =
            SourcePreferenceBody(
                value.id,
                value.label,
                value.type,
                JsonValues.element(value.defaultValue),
                value.description,
                value.choices.map(ChoiceBody::of),
            )
    }
}

@Serializable
private data class SourcePreferencesBody(
    val definitions: List<SourcePreferenceBody>,
    val values: JsonElement,
)

@Serializable
private data class BrowserAccessBody(
    val url: String,
    val expiresAt: Long,
) {
    override fun toString(): String = "BrowserAccessBody(redacted)"

    companion object {
        fun of(value: BrowserAccess) = BrowserAccessBody(value.url, value.expiresAt)
    }
}

@Serializable
private data class ChapterVerificationBody(
    val status: String,
    val pageCount: Int,
    val mismatchedPages: List<Int>,
    val metadataMismatch: Boolean,
) {
    companion object {
        fun of(value: ChapterVerification) =
            ChapterVerificationBody(value.status.name, value.pageCount, value.mismatchedPages, value.metadataMismatch)
    }
}
