package app.mangahappiness.server.routes.sources

import app.mangahappiness.application.RepositoryHeader
import app.mangahappiness.application.SourceFailure
import app.mangahappiness.application.models.ChapterView
import app.mangahappiness.application.models.DetailsView
import app.mangahappiness.application.models.MangaView
import app.mangahappiness.application.models.ReplacedChapterView
import app.mangahappiness.application.services.SourceLifecycleService
import app.mangahappiness.application.services.SourceRepositoryService
import app.mangahappiness.domain.models.catalog.CatalogPart
import app.mangahappiness.domain.models.library.LibraryRuleViolation
import app.mangahappiness.domain.models.library.WorkMetadataEdit
import app.mangahappiness.domain.models.source.SourceCodeVersion
import app.mangahappiness.domain.models.source.SourceDescriptor
import app.mangahappiness.domain.models.source.lifecycle.SourceLifecycleOperation
import app.mangahappiness.domain.models.source.repository.RepositoryOffer
import app.mangahappiness.domain.models.source.repository.SourceRepository
import app.mangahappiness.domain.models.user.UserRole
import app.mangahappiness.domain.services.SourceLifecycleBusinessService
import app.mangahappiness.server.http.CacheControls
import app.mangahappiness.server.http.JSON
import app.mangahappiness.server.http.blocking
import app.mangahappiness.server.http.components
import app.mangahappiness.server.http.pathParameter
import app.mangahappiness.server.http.query
import app.mangahappiness.server.http.rawHeader
import app.mangahappiness.server.http.receiveJson
import app.mangahappiness.server.http.requiredQuery
import app.mangahappiness.server.http.respondCover
import app.mangahappiness.server.http.respondFresh
import app.mangahappiness.server.http.respondJson
import app.mangahappiness.server.http.respondNoContent
import app.mangahappiness.server.http.session
import app.mangahappiness.server.payloads.WorkMetadataView
import io.ktor.http.HttpHeaders
import io.ktor.server.request.receiveChannel
import io.ktor.server.response.respondBytes
import io.ktor.server.routing.Route
import io.ktor.server.routing.application
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.put
import io.ktor.utils.io.discard
import io.ktor.utils.io.jvm.javaio.toInputStream
import kotlinx.serialization.Serializable

/** Repositories, the source catalog, installations and their operations, and library work maintenance. */
fun Route.sourceManagementRoutes() {
    val components = application.components
    val repositories = components.sources.repositories
    val lifecycle = components.downloads.sourceLifecycle
    val migration = components.library.migration
    val management = components.library.management
    val serverWorkRemoval = components.library.serverWorkRemoval

    get("/api/source-repositories") {
        call.respondJson(call.blocking { repositories.repositories().map { repositoryView(repositories, it) } })
    }
    post("/api/source-repositories") {
        val request = call.receiveJson<RepositoryRegistration>()
        call.respondJson(
            call.blocking { repositoryView(repositories, repositories.register(request.url, request.headers?.map { it.header() })) },
        )
    }
    post("/api/source-repositories/test") {
        val request = call.receiveJson<RepositoryRegistration>()
        call.respondJson(
            RepositoryTestView(call.blocking { repositories.test(request.url, request.headers.orEmpty().map { it.header() }) }),
        )
    }
    get("/api/source-repositories/{id}/index") {
        val id = call.pathParameter("id")
        val document = call.blocking { repositories.document(id) }
        call.response.headers.append(HttpHeaders.CacheControl, CacheControls.NO_STORE)
        call.response.headers.append("X-Content-Type-Options", "nosniff")
        call.rawHeader(HttpHeaders.ContentType, JSON)
        call.respondBytes(document.toByteArray(Charsets.UTF_8))
    }
    get("/api/source-repositories/{id}/authentication") {
        val id = call.pathParameter("id")
        val headers = call.blocking { repositories.headers(id) }
        call.respondFresh(RepositoryHeadersView(headers.map { RepositoryHeaderBody(it.name, it.value) }))
    }
    put("/api/source-repositories/{id}") {
        val id = call.pathParameter("id")
        val request = call.receiveJson<RepositoryUpdateRequest>()
        call.respondJson(
            call.blocking {
                repositoryView(
                    repositories,
                    repositories.update(id, request.url, request.headers.map { it.header() }, request.expectedRevision),
                )
            },
        )
    }
    post("/api/source-repositories/{id}/authentication") {
        val id = call.pathParameter("id")
        val request = call.receiveJson<RepositoryAuthenticationRequest>()
        call.respondJson(
            call.blocking { repositoryView(repositories, repositories.setAuthentication(id, request.headers?.map { it.header() })) },
        )
    }
    delete("/api/source-repositories/{id}") {
        val id = call.pathParameter("id")
        call.blocking { repositories.remove(id) }
        call.respondNoContent()
    }
    post("/api/source-repositories/{id}/refresh") {
        val id = call.pathParameter("id")
        call.respondJson(call.blocking { repositoryView(repositories, repositories.refresh(id)) })
    }
    // Reads every index again, as opening "install new source" does; a failing index keeps its last catalog.
    post("/api/source-repositories/refresh") {
        call.respondJson(call.blocking { repositories.refreshAll().map { repositoryView(repositories, it) } })
    }
    get("/api/source-catalog") {
        call.respondJson(call.blocking { repositories.offers().map(::offer) })
    }
    get("/api/source-installations") {
        val views =
            call.blocking {
                val installations = lifecycle.installations()
                val offered = repositories.offersOf(installations.map { it.sourceId }).groupBy { it.source.descriptor.id }
                installations.map { installed ->
                    val available = offered[installed.sourceId].orEmpty()
                    InstallationView(
                        installed.sourceId,
                        installed.source.descriptor.name,
                        installed.source.descriptor.language,
                        installed.source.descriptor.version,
                        installed.revision,
                        installed.source.hash,
                        installed.status.name,
                        installed.errorCode,
                        installed.originKind.name,
                        installed.repositoryId,
                        installed.originUrl,
                        installed.repositoryId == null && installed.originKind.name == "REPOSITORY",
                        available
                            .filter {
                                it.repositoryId == installed.repositoryId &&
                                    it.source.descriptor.id == installed.sourceId &&
                                    SourceLifecycleBusinessService.offersUpdate(it.source, installed)
                            }.sortedWith { left, right ->
                                val a = left.source.descriptor.version
                                val b = right.source.descriptor.version
                                when {
                                    SourceCodeVersion.isNewer(a, b) -> -1
                                    SourceCodeVersion.isNewer(b, a) -> 1
                                    else -> left.id.compareTo(right.id)
                                }
                            }.map(::offer),
                        available
                            .firstOrNull { it.repositoryId == installed.repositoryId && it.source.descriptor.id == installed.sourceId }
                            ?.let(::offer),
                    )
                }
            }
        call.respondJson(views)
    }
    post("/api/source-installations") {
        val request = call.receiveJson<InstallOfferRequest>()
        call.respondJson(
            call.blocking { operationView(lifecycle, lifecycle.install(request.offerId, request.catalogRevision, request.operationId)) },
        )
    }
    post("/api/source-installations/{sourceId}/update") {
        val sourceId = call.pathParameter("sourceId")
        val request = call.receiveJson<UpdateOfferRequest>()
        call.respondJson(
            call.blocking {
                operationView(
                    lifecycle,
                    lifecycle.update(sourceId, request.expectedRevision, request.offerId, request.catalogRevision, request.operationId),
                )
            },
        )
    }
    post("/api/source-installations/{sourceId}/reinstall") {
        val sourceId = call.pathParameter("sourceId")
        val request = call.receiveJson<UpdateOfferRequest>()
        call.respondJson(
            call.blocking {
                operationView(
                    lifecycle,
                    lifecycle.reinstall(sourceId, request.expectedRevision, request.offerId, request.catalogRevision, request.operationId),
                )
            },
        )
    }
    post("/api/source-installations/{sourceId}/uninstall") {
        val sourceId = call.pathParameter("sourceId")
        val request = call.receiveJson<UninstallRequest>()
        call.respondJson(
            call.blocking { operationView(lifecycle, lifecycle.uninstall(sourceId, request.expectedRevision, request.operationId)) },
        )
    }
    get("/api/source-operations") {
        call.respondJson(call.blocking { lifecycle.operations().map { operationView(lifecycle, it) } })
    }
    get("/api/source-operations/{id}") {
        val id = call.pathParameter("id")
        call.respondJson(call.blocking { operationView(lifecycle, lifecycle.operation(id)) })
    }
    post("/api/source-operations/{id}/cancel") {
        val id = call.pathParameter("id")
        val request = call.receiveJson<OperationCancellation>()
        call.respondJson(call.blocking { operationView(lifecycle, lifecycle.cancel(id, request.expectedRevision)) })
    }
    get("/api/library/entries/{id}") {
        val id = call.pathParameter("id")
        call.respondJson(SourceDetailsView.of(call.blocking { management.libraryEntryById(id) }, call.session().user.role))
    }
    get("/api/library/resolve") {
        val source = call.requiredQuery("source")
        val id = call.requiredQuery("id")
        call.respondJson(SourceDetailsView.of(call.blocking { management.resolveLibrary(source, id) }, call.session().user.role))
    }
    delete("/api/library/entries/{id}") {
        val id = call.pathParameter("id")
        call.blocking { serverWorkRemoval.remove(id) }
        call.respondNoContent()
    }
    post("/api/library/entries/{id}/details") {
        val id = call.pathParameter("id")
        val request = call.receiveJson<LibraryRefreshRequest>()
        val part = CatalogPart.valueOf(request.part)
        call.respondJson(
            SourceDetailsView.of(
                call.blocking { management.refreshLibraryEntry(id, request.expectedBindingRevision, part, request.ifChaptersStale) },
                call.session().user.role,
            ),
        )
    }
    get("/api/library/entries/{id}/cover") {
        val id = call.pathParameter("id")
        call.respondCover(call.blocking { management.libraryCover(id) })
    }
    // The stored copy of a chapter's thumbnail, obtained through the source only when shown without one.
    get("/api/library/entries/{id}/chapters/{chapterId}/thumbnail") {
        val id = call.pathParameter("id")
        val chapterId = call.pathParameter("chapterId")
        call.respondCover(
            call.blocking {
                application.components.sources.chapterThumbnails
                    .library(id, chapterId)
            },
        )
    }
    // Obtains the cover from the source again; on failure the stored copy is kept and a typed error returned.
    post("/api/library/entries/{id}/cover/refresh") {
        val id = call.pathParameter("id")
        call.respondJson(CoverUrlView(call.blocking { management.refreshLibraryCover(id) }))
    }
    // The cover a person chose, streamed with the size limit applied while it is read.
    put("/api/library/entries/{id}/cover") {
        val id = call.pathParameter("id")
        val channel = call.receiveChannel()
        val stored =
            try {
                call.blocking { components.library.metadata.uploadCover(id, channel.toInputStream()) }
            } catch (failure: LibraryRuleViolation) {
                // A bounded rest of a refused file is read so the client receives the answer instead of a reset.
                runCatching { channel.discard(REFUSED_COVER_SWALLOW) }
                throw failure
            }
        call.respondJson(CoverUrlView(call.blocking { management.storedCoverUrl(id, stored) }))
    }
    put("/api/library/entries/{id}/metadata") {
        val id = call.pathParameter("id")
        val request = call.receiveJson<WorkMetadataRequest>()
        call.respondJson(
            SourceDetailsView.of(
                call.blocking {
                    components.library.metadata.edit(id, request.revision, request.edit())
                    management.libraryEntryById(id)
                },
                call.session().user.role,
            ),
        )
    }
    get("/api/library/entries/{id}/migration/targets") {
        val id = call.pathParameter("id")
        call.respondJson(
            call.blocking {
                migration
                    .targets(
                        id,
                    ).map { SourceDescriptorView.of(it.source.descriptor.copy(sourceRevision = it.revision)) }
            },
        )
    }
    post("/api/library/entries/{id}/migration/confirm") {
        val id = call.pathParameter("id")
        val request = call.receiveJson<MigrationConfirmation>()
        call.respondJson(
            SourceDetailsView.of(
                call.blocking {
                    management.libraryEntryById(
                        migration
                            .confirm(
                                id,
                                request.expectedBindingRevision,
                                request.sourceId,
                                request.mangaId,
                                request.keepDownloads,
                                request.useSourceTitle,
                                request.useSourceCover,
                                request.useSourceDescription,
                            ).libraryId,
                    )
                },
                call.session().user.role,
            ),
        )
    }
}

private fun offer(value: RepositoryOffer): SourceOfferView =
    SourceOfferView(
        value.id,
        value.source.nsfw,
        value.source.manifestVersion,
        value.source.descriptor.capabilities,
        value.repositoryId,
        value.catalogRevision,
        value.source.descriptor.id,
        value.source.descriptor.name,
        value.source.descriptor.language,
        value.source.descriptor.version,
        value.source.hash,
        value.source.compatible,
        value.source.compatibilityError,
        value.source.newerThanInstalled,
    )

private fun repositoryView(
    repositories: SourceRepositoryService,
    value: SourceRepository,
): RepositoryView {
    val authentication = repositories.authentication(value.id)
    return RepositoryView(
        value.id,
        value.name,
        value.url,
        value.createdAt,
        value.revision,
        value.queryRevision,
        value.catalogRevision,
        value.lastAttemptAt,
        value.lastSuccessAt,
        value.errorCode,
        value.status.name,
        authentication.status,
        authentication.headerNames,
    )
}

private fun operationView(
    lifecycle: SourceLifecycleService,
    value: SourceLifecycleOperation,
): SourceOperationView {
    var runtimeError: String? = null
    val leases =
        if (value.phase.terminal) {
            0
        } else {
            try {
                lifecycle.runtimeBlockers(value).sumOf { it.activeLeases }
            } catch (failure: SourceFailure) {
                runtimeError = failure.code
                null
            }
        }
    return SourceOperationView(
        value.id,
        value.sourceId,
        value.kind.name,
        value.phase.name,
        value.revision,
        value.expectedInstallationRevision,
        value.target
            ?.descriptor
            ?.version,
        value.errorCode,
        value.cancelRequested,
        lifecycle.blockers(value).map { DownloadBlockerView(it.id, it.mangaTitle, it.chapterName, it.status.name) },
        lifecycle.writerBlockers(value),
        leases,
        runtimeError,
        lifecycle.cleanupJobs(value).count { !it.complete },
    )
}

@Serializable
private data class RepositoryHeaderBody(
    val name: String,
    val value: String,
) {
    fun header() = RepositoryHeader(name, value)

    override fun toString(): String = "RepositoryHeaderBody(redacted)"
}

@Serializable
private class RepositoryRegistration(
    val url: String,
    val headers: List<RepositoryHeaderBody>? = null,
)

@Serializable
private class RepositoryUpdateRequest(
    val url: String,
    val headers: List<RepositoryHeaderBody>,
    val expectedRevision: Long,
)

@Serializable
private class RepositoryAuthenticationRequest(
    val headers: List<RepositoryHeaderBody>? = null,
)

@Serializable
private data class RepositoryHeadersView(
    val headers: List<RepositoryHeaderBody>,
)

@Serializable
private data class RepositoryTestView(
    val extensionCount: Int,
)

@Serializable
private data class RepositoryView(
    val id: String,
    val name: String?,
    val url: String,
    val createdAt: Long,
    val revision: Long,
    val queryRevision: Long,
    val catalogRevision: Long,
    val lastAttemptAt: Long?,
    val lastSuccessAt: Long?,
    val errorCode: String?,
    val status: String,
    val authentication: String,
    val headerNames: List<String>,
)

@Serializable
private data class InstallOfferRequest(
    val offerId: String,
    val catalogRevision: Long,
    val operationId: String,
)

@Serializable
private data class UpdateOfferRequest(
    val offerId: String,
    val catalogRevision: Long,
    val operationId: String,
    val expectedRevision: String,
)

@Serializable
private data class UninstallRequest(
    val operationId: String,
    val expectedRevision: String,
)

@Serializable
private data class OperationCancellation(
    val expectedRevision: Long,
)

@Serializable
private data class LibraryRefreshRequest(
    val expectedBindingRevision: Long,
    val part: String = CatalogPart.ALL.name,
    val ifChaptersStale: Boolean = false,
)

@Serializable
private data class MigrationConfirmation(
    val expectedBindingRevision: Long,
    val sourceId: String,
    val mangaId: String,
    val keepDownloads: Boolean = true,
    val useSourceTitle: Boolean = true,
    val useSourceCover: Boolean = true,
    val useSourceDescription: Boolean = true,
)

/** A null [title] or [description] follows the source again; [alternativeTitles] is the whole list the person left. */
@Serializable
private data class WorkMetadataRequest(
    val revision: Long,
    val title: String? = null,
    val description: String? = null,
    val alternativeTitles: List<String>,
) {
    fun edit() = WorkMetadataEdit(title, description, alternativeTitles)
}

@Serializable
private data class SourceOfferView(
    val id: String,
    val nsfw: Boolean,
    val manifestVersion: Long,
    val capabilities: Map<String, Boolean>,
    val repositoryId: String,
    val catalogRevision: Long,
    val sourceId: String,
    val name: String,
    val language: String,
    val version: String,
    val hash: String,
    val compatible: Boolean,
    val compatibilityError: String?,
    val newerThanInstalled: Boolean,
)

@Serializable
private data class InstallationView(
    val sourceId: String,
    val name: String,
    val language: String,
    val version: String,
    val revision: String,
    val hash: String,
    val status: String,
    val errorCode: String?,
    val originKind: String,
    val repositoryId: String?,
    val originUrl: String?,
    val originMissing: Boolean,
    val updates: List<SourceOfferView>,
    /** The registered origin's current offer of this source, which "force reinstall" installs whatever its version. */
    val reinstallOffer: SourceOfferView?,
)

@Serializable
private data class DownloadBlockerView(
    val id: String,
    val mangaTitle: String,
    val chapterName: String,
    val status: String,
)

@Serializable
private data class SourceOperationView(
    val id: String,
    val sourceId: String,
    val kind: String,
    val phase: String,
    val revision: Long,
    val expectedInstallationRevision: String?,
    val targetVersion: String?,
    val errorCode: String?,
    val cancelRequested: Boolean,
    val blockers: List<DownloadBlockerView>,
    val writers: List<String>,
    val runtimeLeases: Long?,
    val runtimeError: String?,
    val pendingCleanup: Int,
)

@Serializable
private data class SourceDescriptorView(
    val id: String,
    val name: String,
    val language: String,
    val version: String,
    val capabilities: Map<String, Boolean>,
    val sourceRevision: String?,
) {
    companion object {
        fun of(value: SourceDescriptor) =
            SourceDescriptorView(value.id, value.name, value.language, value.version, value.capabilities, value.sourceRevision)
    }
}

@Serializable
private data class SourceMangaView(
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
            SourceMangaView(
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
private data class SourceReplacedChapterView(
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
            SourceReplacedChapterView(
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
private data class SourceChapterView(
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
    val replaced: List<SourceReplacedChapterView>,
    val downloadedPreviousVersion: Boolean,
    val latestVersionId: String?,
    val variants: List<SourceReplacedChapterView>,
    /** The downloaded chapter read for this chapter, for deleting its files. */
    val downloadId: String?,
    /** A chapter a chapter import created because the source does not list it. */
    val local: Boolean,
    /** Relative link of the chapter's thumbnail (versioned by content once stored), absent without one. */
    val thumbnailUrl: String? = null,
) {
    companion object {
        fun of(value: ChapterView) =
            SourceChapterView(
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
                value.replaced.map(SourceReplacedChapterView::of),
                value.downloadedPreviousVersion,
                value.latestVersionId,
                value.variants.map(SourceReplacedChapterView::of),
                value.downloadId,
                value.local,
                value.thumbnailUrl,
            )
    }
}

@Serializable
private data class SourceDetailsView(
    val manga: SourceMangaView,
    val chapters: List<SourceChapterView>,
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
        ) = SourceDetailsView(
            SourceMangaView.of(value.manga),
            value.chapters.map(SourceChapterView::of),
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
private data class CoverUrlView(
    val coverUrl: String,
)

/** How much of a refused cover is read before answering. */
private const val REFUSED_COVER_SWALLOW = 2L * 1024 * 1024
