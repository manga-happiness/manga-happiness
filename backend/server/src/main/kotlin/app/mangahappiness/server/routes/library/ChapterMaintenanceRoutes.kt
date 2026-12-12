package app.mangahappiness.server.routes.library

import app.mangahappiness.application.ChapterMaintenanceFailure
import app.mangahappiness.application.models.ChapterMaintenanceOverview
import app.mangahappiness.application.models.ChapterMaintenanceProgress
import app.mangahappiness.application.models.ChapterMaintenanceStatus
import app.mangahappiness.domain.models.image.ImageConversionTarget
import app.mangahappiness.domain.models.maintenance.ChapterMaintenanceTask
import app.mangahappiness.server.http.ApiError
import app.mangahappiness.server.http.ApiErrors
import app.mangahappiness.server.http.CacheControls
import app.mangahappiness.server.http.blocking
import app.mangahappiness.server.http.components
import app.mangahappiness.server.http.receiveJson
import app.mangahappiness.server.http.respondFresh
import app.mangahappiness.server.http.respondJson
import app.mangahappiness.server.http.session
import io.ktor.http.HttpStatusCode
import io.ktor.server.plugins.statuspages.StatusPagesConfig
import io.ktor.server.routing.Route
import io.ktor.server.routing.application
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import kotlinx.serialization.Serializable

/**
 * The bulk maintenance of downloaded chapters on the "Manutenção" tab, for administrators: the
 * active or last run of each kind (image format and container conversion), starting a run of
 * either kind and cancelling the active run, whatever its kind. Every answer is `no-store`; the tab
 * follows the runs through the `chapter-maintenance` event, which carries only the maintenance
 * revision.
 */
fun Route.chapterMaintenanceRoutes() {
    val maintenance = application.components.chapterMaintenance.administration

    get("/api/automation/chapter-maintenance") {
        call.respondFresh(call.blocking { ChapterMaintenanceView.of(maintenance.overview()) })
    }
    post("/api/automation/chapter-maintenance/image-format") {
        val body = call.receiveJson<ImageFormatBody>()
        val requestedBy = call.session().user.id
        // A run just recorded has no chapter in progress yet.
        val view =
            call.blocking {
                MaintenanceRunView.of(
                    ChapterMaintenanceStatus(
                        maintenance.startImageFormat(body.format, body.quality, body.categoryIds, requestedBy, body.sourceFormats),
                        null,
                    ),
                )
            }
        call.respondJson(view, HttpStatusCode.Created, CacheControls.NO_STORE)
    }
    post("/api/automation/chapter-maintenance/container") {
        val body = call.receiveJson<ContainerBody>()
        val requestedBy = call.session().user.id
        val view =
            call.blocking {
                MaintenanceRunView.of(
                    ChapterMaintenanceStatus(maintenance.startContainer(body.target, body.categoryIds, requestedBy), null),
                )
            }
        call.respondJson(view, HttpStatusCode.Created, CacheControls.NO_STORE)
    }
    post("/api/automation/chapter-maintenance/cancel") {
        call.respondFresh(
            call.blocking {
                maintenance.cancel()
                ChapterMaintenanceView.of(maintenance.overview())
            },
        )
    }
}

/**
 * A run already active, of any kind, is a conflict; an invalid format, quality, filter, target or
 * category is a validation error.
 */
internal fun StatusPagesConfig.chapterMaintenanceErrors() {
    exception<ChapterMaintenanceFailure> { call, error ->
        val status =
            if (error.code == ChapterMaintenanceFailure.ALREADY_RUNNING) HttpStatusCode.Conflict else HttpStatusCode.UnprocessableEntity
        ApiErrors.respond(call, status, ApiError(error.code), CacheControls.NO_STORE)
    }
}

@Serializable
private data class ImageFormatBody(
    /** `JPEG`, `WEBP` or `PNG`. */
    val format: String,
    /** 1..100 for JPEG and WebP; absent (or null) for PNG, which has none. */
    val quality: Int? = null,
    val categoryIds: List<String> = emptyList(),
    /** The "convert only from" filter: format names, every format when absent; never empty. */
    val sourceFormats: List<String>? = null,
)

@Serializable
private data class ContainerBody(
    val target: String,
    val categoryIds: List<String> = emptyList(),
)

@Serializable
private data class ChapterMaintenanceView(
    val imageFormat: MaintenanceRunView?,
    val container: MaintenanceRunView?,
) {
    companion object {
        fun of(overview: ChapterMaintenanceOverview) =
            ChapterMaintenanceView(overview.imageFormat?.let(MaintenanceRunView::of), overview.container?.let(MaintenanceRunView::of))
    }
}

@Serializable
private data class MaintenanceRunView(
    val id: String,
    val kind: String,
    /** The target image format, only for an image format run. */
    val format: String?,
    /** The image quality, only for a JPEG or WebP image format run. */
    val quality: Int?,
    /** The "convert only from" filter in canonical order, only for an image format run (every format when it had none). */
    val sourceFormats: List<String>?,
    /** The target container (`CBZ` or `FOLDER`), only for a container run. */
    val target: String?,
    val categoryIds: List<String>,
    val state: String,
    val total: Int,
    val converted: Int,
    val already: Int,
    val failed: Int,
    val remaining: Int,
    val revision: Long,
    val startedAt: Long,
    val finishedAt: Long?,
    val requestedBy: String?,
    /** The chapter being processed, only for the run in progress; never persisted. */
    val current: MaintenanceChapterView?,
) {
    companion object {
        fun of(status: ChapterMaintenanceStatus): MaintenanceRunView {
            val run = status.run
            val image = run.task as? ChapterMaintenanceTask.ImageFormat
            val container = run.task as? ChapterMaintenanceTask.Container
            return MaintenanceRunView(
                run.id,
                run.kind.name,
                image?.format?.name,
                image?.quality,
                image?.sources?.let(ImageConversionTarget::sourceNames),
                container?.target?.name,
                run.categoryIds,
                run.state.name,
                run.total,
                run.converted,
                run.already,
                run.failed,
                run.remaining,
                run.revision,
                run.startedAt,
                run.finishedAt,
                run.requestedBy,
                status.progress?.let(MaintenanceChapterView::of),
            )
        }
    }
}

@Serializable
private data class MaintenanceChapterView(
    val downloadId: String,
    val workTitle: String?,
    val chapterTitle: String?,
    val filesDone: Int,
    val filesTotal: Int,
) {
    companion object {
        fun of(value: ChapterMaintenanceProgress) =
            MaintenanceChapterView(value.downloadId, value.workTitle, value.chapterTitle, value.filesDone, value.filesTotal)
    }
}
