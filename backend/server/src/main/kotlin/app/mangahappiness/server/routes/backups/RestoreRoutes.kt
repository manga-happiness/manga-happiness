package app.mangahappiness.server.routes.backups

import app.mangahappiness.application.models.RestoreFileHeader
import app.mangahappiness.application.models.RestoreOptions
import app.mangahappiness.application.models.RestoreOutput
import app.mangahappiness.application.models.RestoreReport
import app.mangahappiness.application.models.RestoreSession
import app.mangahappiness.application.models.RestoreSource
import app.mangahappiness.application.models.RestoreWork
import app.mangahappiness.application.services.RestoreService
import app.mangahappiness.domain.models.catalog.ChapterNumber
import app.mangahappiness.server.http.CacheControls
import app.mangahappiness.server.http.blocking
import app.mangahappiness.server.http.components
import app.mangahappiness.server.http.pathParameter
import app.mangahappiness.server.http.receiveJson
import app.mangahappiness.server.http.respondFresh
import app.mangahappiness.server.http.respondNoContent
import app.mangahappiness.server.http.session
import io.ktor.server.request.receiveChannel
import io.ktor.server.routing.Route
import io.ktor.server.routing.application
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.put
import io.ktor.server.routing.route
import io.ktor.utils.io.jvm.javaio.toInputStream
import kotlinx.serialization.Serializable

/**
 * The restore wizard, for administrators only. Each call answers the whole session, so a reopened
 * browser resumes where it stopped; nothing is replaced before `apply`. Never cached.
 */
fun Route.restoreRoutes() {
    val restore = application.components.restore.service

    route("/api/restore") {
        get {
            call.respondFresh(call.blocking { overview(restore) })
        }
        post {
            val body = call.receiveJson<StartRequest>()
            val restorer = call.session().user.id
            call.blocking { restore.start(body.keepDownloads, restorer) }
            call.respondFresh(call.blocking { overview(restore) })
        }
        delete {
            call.blocking { restore.cancel() }
            call.respondNoContent(CacheControls.NO_STORE)
        }
        // The backup file as the request body, streamed to the work folder.
        put("/file") {
            val channel = call.receiveChannel()
            val header = call.blocking { restore.upload(channel.toInputStream()) }
            call.respondFresh(HeaderView.of(header))
        }
        post("/open") {
            val body = call.receiveJson<OpenRequest>()
            call.blocking { restore.open(body.password) }
            call.respondFresh(call.blocking { overview(restore) })
        }
        put("/options") {
            val body = call.receiveJson<OptionsRequest>()
            call.blocking {
                restore.options(RestoreOptions(body.keepAccount, body.keptAccountGroups.toSet(), body.keepSecrets, body.uninstallUnlisted))
            }
            call.respondFresh(call.blocking { overview(restore) })
        }
        post("/sources/review") {
            call.blocking { restore.reviewSources() }
            call.respondFresh(call.blocking { overview(restore) })
        }
        post("/sources/install") {
            val body = call.receiveJson<InstallRequest>()
            call.blocking { restore.install(body.sourceIds.toSet()) }
            call.respondFresh(call.blocking { overview(restore) })
        }
        post("/sources/done") {
            call.blocking { restore.finishSources() }
            call.respondFresh(call.blocking { overview(restore) })
        }
        put("/works/{libraryId}") {
            val libraryId = call.pathParameter("libraryId")
            val body = call.receiveJson<SelectRequest>()
            call.blocking { restore.select(libraryId, body.selected) }
            call.respondFresh(call.blocking { overview(restore) })
        }
        post("/works/{libraryId}/source") {
            val libraryId = call.pathParameter("libraryId")
            val body = call.receiveJson<ReplaceRequest>()
            call.blocking { restore.replaceSource(libraryId, body.sourceId, body.mangaId) }
            call.respondFresh(call.blocking { overview(restore) })
        }
        post("/works/done") {
            call.blocking { restore.finishWorks() }
            call.respondFresh(call.blocking { overview(restore) })
        }
        post("/downloads/assign") {
            val body = call.receiveJson<AssignRequest>()
            call.blocking { restore.assign(body.jobIds.toSet(), body.libraryId, body.chapterId, body.delete) }
            call.respondFresh(call.blocking { overview(restore) })
        }
        post("/downloads/accept-suggestions") {
            call.blocking { restore.acceptSuggestions() }
            call.respondFresh(call.blocking { overview(restore) })
        }
        post("/downloads/done") {
            call.blocking { restore.finishDownloads() }
            call.respondFresh(call.blocking { overview(restore) })
        }
        post("/apply") {
            call.blocking { restore.apply() }
            call.respondFresh(call.blocking { overview(restore) })
        }
        post("/undo") {
            call.blocking { restore.undo() }
            call.respondNoContent(CacheControls.NO_STORE)
        }
    }
}

private fun overview(restore: RestoreService): RestoreOverview {
    val session = restore.current()
    return RestoreOverview(
        session = session?.let { SessionView.of(it, if (it.step.name == "CONFIRM") restore.deletions(it) else null) },
        report = restore.report()?.let(ReportView::of),
        undoAvailable = restore.undoAvailable(),
    )
}

@Serializable
private data class HeaderView(
    val createdAt: Long,
    val origin: String,
    val groups: List<String>,
    val encrypted: Boolean,
    val applicationVersion: String,
    val schemaVersion: String,
) {
    companion object {
        fun of(value: RestoreFileHeader) =
            HeaderView(value.createdAt, value.origin, value.groups, value.encrypted, value.applicationVersion, value.schemaVersion)
    }
}

@Serializable
private data class SourceView(
    val sourceId: String,
    val repositoryUrl: String?,
    val backupVersion: String,
    val offeredVersion: String?,
    val installedVersion: String?,
    val state: String,
    val reason: String?,
) {
    companion object {
        fun of(value: RestoreSource) =
            SourceView(
                value.sourceId,
                value.repositoryUrl,
                value.backupVersion,
                value.offeredVersion,
                value.installedVersion,
                value.state.name,
                value.reason,
            )
    }
}

@Serializable
private data class ChapterView(
    val chapterId: String,
    val name: String,
    val number: String?,
)

@Serializable
private data class WorkView(
    val libraryId: String,
    val title: String,
    val sourceId: String?,
    val mangaId: String?,
    val selected: Boolean,
    val targetSourceId: String?,
    val targetMangaId: String?,
    val targetTitle: String?,
    val chapters: List<ChapterView>,
) {
    companion object {
        fun of(value: RestoreWork): WorkView {
            val replacement = value.replacement
            return WorkView(
                value.libraryId,
                value.title,
                value.sourceId,
                value.mangaId,
                value.selected,
                value.targetSourceId,
                replacement?.manga?.reference?.id ?: value.mangaId,
                replacement?.manga?.title,
                replacement?.chapters?.map { ChapterView(it.reference.id, it.name, ChapterNumber.of(it)?.text) }
                    ?: value.chapters.map { ChapterView(it.chapterId, it.name, it.numberCanonical) },
            )
        }
    }
}

@Serializable
private data class OutputView(
    val jobId: String,
    val name: String,
    val sourceId: String?,
    val mangaId: String?,
    val chapterId: String?,
    val number: String?,
    val state: String,
    val reason: String?,
    val libraryId: String?,
    val targetChapterId: String?,
    val suggestedLibraryId: String?,
    val suggestedChapterId: String?,
) {
    companion object {
        fun of(value: RestoreOutput) =
            OutputView(
                value.jobId,
                value.name,
                value.sourceId,
                value.mangaId,
                value.chapterId,
                value.number,
                value.state.name,
                value.reason,
                value.libraryId,
                value.targetChapterId,
                value.suggestedLibraryId,
                value.suggestedChapterId,
            )
    }
}

@Serializable
private data class SessionView(
    val id: String,
    val step: String,
    val keepDownloads: Boolean,
    val createdAt: Long,
    val header: HeaderView?,
    val counts: Map<String, Long>,
    val pending: List<String>,
    val sources: List<SourceView>,
    val works: List<WorkView>,
    val outputs: List<OutputView>,
    /** At the confirmation: how many downloads applying deletes. */
    val deletions: Int?,
    val account: AccountView?,
    val options: OptionsView,
    /** At the confirmation: what applying removes outside the replaced groups. */
    val impact: ImpactView?,
) {
    companion object {
        fun of(
            value: RestoreSession,
            deletions: Int?,
        ) = SessionView(
            value.id,
            value.step.name,
            value.keepDownloads,
            value.createdAt,
            value.header?.let(HeaderView::of),
            value.counts,
            value.pending,
            value.sources.map(SourceView::of),
            value.works.map(WorkView::of),
            value.outputs.map(OutputView::of),
            deletions,
            value.account?.let { AccountView(it.inFile, it.conflict) },
            value.options.let { OptionsView(it.keepAccount, it.keptAccountGroups.sorted(), it.keepSecrets, it.uninstallUnlisted) },
            value.impact?.let {
                ImpactView(it.removed, it.sessionsEnding, it.administrator, it.serverDefaultsDiscarded, it.personalDefaultsDiscarded)
            },
        )
    }
}

@Serializable
private data class ReportView(
    val appliedAt: Long,
    val sourcesInstalled: List<String>,
    val sourcesFailed: List<SourceView>,
    val worksRestored: List<String>,
    val worksSkipped: List<String>,
    val unmatchedProgress: List<String>,
    val downloadsLinked: Int,
    val downloadsDeleted: Int,
    val pending: List<String>,
    val undone: Boolean,
    val groupsReplaced: List<String>,
    val groupsKept: List<String>,
    val removed: Map<String, Long>,
    val sessionsEnded: Long,
    val sourcesUninstalled: List<String>,
    val serverDefaultsDiscarded: List<String>,
    val personalDefaultsDiscarded: List<String>,
) {
    companion object {
        fun of(value: RestoreReport) =
            ReportView(
                value.appliedAt,
                value.sourcesInstalled,
                value.sourcesFailed.map(SourceView::of),
                value.worksRestored,
                value.worksSkipped,
                value.unmatchedProgress,
                value.downloadsLinked,
                value.downloadsDeleted,
                value.pending,
                value.undone,
                value.groupsReplaced,
                value.groupsKept,
                value.removed,
                value.sessionsEnded,
                value.sourcesUninstalled,
                value.serverDefaultsDiscarded,
                value.personalDefaultsDiscarded,
            )
    }
}

/** The restoring administrator's account against the file: whether it has it, and whether another account has its username. */
@Serializable
private data class AccountView(
    val inFile: Boolean,
    val conflict: Boolean,
)

@Serializable
private data class OptionsView(
    val keepAccount: Boolean,
    val keptAccountGroups: List<String>,
    val keepSecrets: Boolean,
    val uninstallUnlisted: Boolean,
)

@Serializable
private data class ImpactView(
    val removed: Map<String, Long>,
    val sessionsEnding: Long,
    val administrator: Boolean,
    /** Default categories applying drops for lack of a restored category with their name. */
    val serverDefaultsDiscarded: List<String>,
    val personalDefaultsDiscarded: List<String>,
)

@Serializable
private data class RestoreOverview(
    val session: SessionView?,
    val report: ReportView?,
    val undoAvailable: Boolean,
)

@Serializable
private data class StartRequest(
    val keepDownloads: Boolean,
)

/** The password exactly as typed; never trimmed, never logged. */
@Serializable
private data class OpenRequest(
    val password: String? = null,
) {
    override fun toString(): String = "OpenRequest(***)"
}

@Serializable
private data class OptionsRequest(
    val keepAccount: Boolean = true,
    val keptAccountGroups: List<String> = emptyList(),
    val keepSecrets: Boolean = false,
    val uninstallUnlisted: Boolean = false,
)

@Serializable
private data class InstallRequest(
    val sourceIds: List<String>,
)

@Serializable
private data class SelectRequest(
    val selected: Boolean,
)

@Serializable
private data class ReplaceRequest(
    val sourceId: String,
    val mangaId: String,
)

@Serializable
private data class AssignRequest(
    val jobIds: List<String>,
    val libraryId: String? = null,
    val chapterId: String? = null,
    val delete: Boolean = false,
)
