package app.mangahappiness.server.routes.storage

import app.mangahappiness.application.StorageFailure
import app.mangahappiness.server.http.ApiErrors
import app.mangahappiness.server.http.CacheControls
import app.mangahappiness.server.http.blocking
import app.mangahappiness.server.http.components
import app.mangahappiness.server.http.pathParameter
import app.mangahappiness.server.http.respondFresh
import app.mangahappiness.server.http.respondJson
import io.ktor.http.HttpStatusCode
import io.ktor.server.plugins.statuspages.StatusPagesConfig
import io.ktor.server.routing.Route
import io.ktor.server.routing.application
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.route
import kotlinx.serialization.Serializable

/** Disk usage of stored covers, chapter thumbnails and downloaded chapters, and their user-confirmed removal. */
fun Route.storageRoutes() {
    val storage = application.components.downloads.storage
    route("/api/storage") {
        get {
            val usage = call.blocking { storage.usage() }
            call.respondFresh(StorageUsageResponse(usage.coversBytes, usage.chaptersBytes, usage.totalBytes, usage.thumbnailsBytes))
        }
        post("/covers/delete") {
            val cleanup = call.blocking { storage.deleteCovers() }
            call.respondFresh(StorageCleanupResponse(cleanup.freedBytes))
        }
        post("/thumbnails/delete") {
            val cleanup = call.blocking { storage.deleteThumbnails() }
            call.respondFresh(StorageCleanupResponse(cleanup.freedBytes))
        }
        post("/chapters/delete") {
            val cleanup = call.blocking { storage.deleteChapters() }
            call.respondFresh(StorageCleanupResponse(cleanup.freedBytes, cleanup.removed, cleanup.failed))
        }
        // Deletes the files of one downloaded chapter, then its record; the job that produced it stays in the history.
        post("/chapters/{downloadId}/delete") {
            val downloadId = call.pathParameter("downloadId")
            val cleanup = call.blocking { storage.deleteChapter(downloadId) }
            call.respondFresh(StorageCleanupResponse(cleanup.freedBytes, cleanup.removed, cleanup.failed))
        }
    }
}

fun StatusPagesConfig.storageErrors() {
    exception<StorageFailure> { call, error ->
        val status =
            when (error.code) {
                "STORAGE_UNAVAILABLE" -> HttpStatusCode.ServiceUnavailable
                "CHAPTER_OUTPUT_NOT_FOUND" -> HttpStatusCode.NotFound
                else -> HttpStatusCode.Conflict
            }
        if (status.value >= 500) ApiErrors.logServerFailure(call, status, error.code)
        call.respondJson(
            StorageErrorResponse.serializer(),
            StorageErrorResponse(error.code, error.cleanup?.freedBytes, error.cleanup?.removed, error.cleanup?.failed),
            status,
            CacheControls.NO_STORE,
        )
    }
}

@Serializable
private data class StorageUsageResponse(
    val coversBytes: Long,
    val chaptersBytes: Long,
    val totalBytes: Long,
    val thumbnailsBytes: Long,
)

@Serializable
private data class StorageCleanupResponse(
    val freedBytes: Long,
    val removed: Int? = null,
    val failed: Int? = null,
)

@Serializable
private data class StorageErrorResponse(
    val code: String,
    val freedBytes: Long? = null,
    val removed: Int? = null,
    val failed: Int? = null,
)
