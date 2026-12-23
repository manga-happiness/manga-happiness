package app.mangahappiness.server.routes.backups

import app.mangahappiness.application.BackupFailure
import app.mangahappiness.application.services.BackupService
import app.mangahappiness.domain.models.backup.BackupGroup
import app.mangahappiness.domain.models.backup.BackupRuleViolation
import app.mangahappiness.domain.models.backup.BackupSettings
import app.mangahappiness.domain.models.backup.StoredBackup
import app.mangahappiness.domain.services.BackupBusinessService
import app.mangahappiness.server.http.ApiError
import app.mangahappiness.server.http.ApiErrors
import app.mangahappiness.server.http.CacheControls
import app.mangahappiness.server.http.blocking
import app.mangahappiness.server.http.components
import app.mangahappiness.server.http.pathParameter
import app.mangahappiness.server.http.receiveJson
import app.mangahappiness.server.http.respondFresh
import app.mangahappiness.server.http.respondNoContent
import app.mangahappiness.server.http.respondStream
import app.mangahappiness.server.payloads.BackupSettingsRequest
import app.mangahappiness.server.payloads.BackupSettingsView
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.plugins.statuspages.StatusPagesConfig
import io.ktor.server.routing.Route
import io.ktor.server.routing.application
import io.ktor.server.routing.delete
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.put
import io.ktor.server.routing.route
import kotlinx.serialization.Serializable

/**
 * Backups, for administrators only: the list with download (streamed as stored, never cached) and
 * deletion, manual creation with the selection and optional password chosen on screen, and the
 * schedule with its own password (only whether one is set is ever returned) and the number of
 * automatic backups kept in rotation. Every answer is `no-store`.
 */
fun Route.backupRoutes() {
    val backups = application.components.backups.service

    route("/api/backups") {
        get {
            call.respondFresh(call.blocking { overview(backups) })
        }
        post {
            val body = call.receiveJson<CreateBackupRequest>()
            val created = call.blocking { backups.create(BackupBusinessService.groups(body.groups), body.password) }
            call.respondFresh(BackupView.of(created))
        }
        put("/settings") {
            val body = call.receiveJson<BackupSettingsRequest>()
            call.blocking {
                backups.saveSettings(
                    BackupSettings(
                        groups = BackupBusinessService.groups(body.groups),
                        intervalHours = body.intervalHours,
                        usePassword = body.usePassword,
                        enabled = body.enabled,
                        retention = body.retention,
                    ),
                )
            }
            call.respondFresh(call.blocking { overview(backups) })
        }
        put("/password") {
            val body = call.receiveJson<BackupPasswordRequest>()
            call.blocking { backups.savePassword(body.password) }
            call.respondNoContent(CacheControls.NO_STORE)
        }
        delete("/password") {
            call.blocking { backups.savePassword(null) }
            call.respondNoContent(CacheControls.NO_STORE)
        }
        get("/files/{id}") {
            val id = call.pathParameter("id")
            val content = call.blocking { backups.open(id) }
            call.response.headers.append(HttpHeaders.CacheControl, CacheControls.NO_STORE)
            call.response.headers.append(HttpHeaders.ContentDisposition, "attachment; filename=\"${content.name}\"")
            call.respondStream("application/octet-stream", content.bytes, content.input)
        }
        delete("/files/{id}") {
            val id = call.pathParameter("id")
            call.blocking { backups.delete(id) }
            call.respondNoContent(CacheControls.NO_STORE)
        }
    }
}

/** Backup failures: missing files are `404`, invalid input `400`, unreadable files `422`, the rest `409`. */
fun StatusPagesConfig.backupErrors() {
    exception<BackupRuleViolation> { call, error ->
        ApiErrors.respond(call, HttpStatusCode.BadRequest, ApiError(error.code), CacheControls.NO_STORE)
    }
    exception<BackupFailure> { call, error ->
        val status =
            when (error.code) {
                BackupFailure.NOT_FOUND, BackupFailure.RESTORE_NOT_FOUND -> HttpStatusCode.NotFound

                BackupFailure.FAILED -> HttpStatusCode.InternalServerError

                BackupFailure.INVALID_FILE, BackupFailure.UNSUPPORTED_FORMAT, BackupFailure.CORRUPTED, BackupFailure.WRONG_PASSWORD,
                BackupFailure.PASSWORD_REQUIRED, BackupFailure.NEWER_SCHEMA, BackupFailure.UNSUPPORTED_SCHEMA,
                -> HttpStatusCode.UnprocessableEntity

                else -> HttpStatusCode.Conflict
            }
        ApiErrors.respond(call, status, ApiError(error.code), CacheControls.NO_STORE)
    }
}

private fun overview(backups: BackupService): BackupOverview =
    BackupOverview(
        groups = BackupGroup.entries.map { GroupView(it.id, it.prerequisites().map(BackupGroup::id)) },
        settings = backupSettingsView(backups),
        passwordSet = backups.passwordSet(),
        lastFailure = backups.lastFailure()?.let { FailureView(it.code, it.at) },
        backups = backups.backups().map(BackupView::of),
        coversBytes = backups.coversBytes(),
    )

internal fun backupSettingsView(backups: BackupService): BackupSettingsView {
    val settings = backups.settings()
    return BackupSettingsView(
        groups = BackupGroup.entries.filter(settings.groups::contains).map { it.id },
        intervalHours = settings.intervalHours,
        usePassword = settings.usePassword,
        enabled = settings.enabled,
        disabledReason = settings.disabledReason,
        retention = settings.retention,
        lastRunAt = settings.lastRunAt,
        nextRunAt = backups.nextRunAt(),
    )
}

@Serializable
private data class GroupView(
    val id: String,
    val requires: List<String>,
)

@Serializable
private data class FailureView(
    val code: String,
    val at: Long,
)

@Serializable
private data class BackupView(
    val id: String,
    val createdAt: Long,
    val origin: String,
    val groups: List<String>,
    val bytes: Long,
    val encrypted: Boolean,
) {
    companion object {
        fun of(value: StoredBackup) =
            BackupView(
                value.id,
                value.createdAt,
                value.origin.name,
                BackupGroup.entries.filter(value.groups::contains).map { it.id },
                value.bytes,
                value.encrypted,
            )
    }
}

@Serializable
private data class BackupOverview(
    val groups: List<GroupView>,
    val settings: BackupSettingsView,
    val passwordSet: Boolean,
    val lastFailure: FailureView?,
    val backups: List<BackupView>,
    /** The bytes the stored covers take now, which a backup with that group adds. */
    val coversBytes: Long,
)

/** The password, when given, is taken exactly as typed and used for this file only. */
@Serializable
private data class CreateBackupRequest(
    val groups: List<String>,
    val password: String? = null,
) {
    override fun toString(): String = "CreateBackupRequest(groups=$groups, password=***)"
}

/** The password of the automatic backups, taken exactly as typed, never trimmed. */
@Serializable
private data class BackupPasswordRequest(
    val password: String,
) {
    override fun toString(): String = "BackupPasswordRequest(***)"
}
