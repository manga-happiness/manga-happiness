package app.mangahappiness.server.http

import app.mangahappiness.application.AccountFailure
import app.mangahappiness.application.AutomationFailure
import app.mangahappiness.application.BrowserAccessFailure
import app.mangahappiness.application.DistributionFailure
import app.mangahappiness.application.QueueFailure
import app.mangahappiness.application.RepositoryTestFailure
import app.mangahappiness.application.SourceFailure
import app.mangahappiness.application.SourceManagementFailure
import app.mangahappiness.domain.models.apikey.ReadingApiKeyRuleViolation
import app.mangahappiness.domain.models.image.ImageEncodingRuleViolation
import app.mangahappiness.domain.models.library.LibraryRuleViolation
import app.mangahappiness.domain.models.reader.ReaderRuleViolation
import app.mangahappiness.domain.models.user.UserRuleViolation
import app.mangahappiness.domain.models.webhook.WebhookRuleViolation
import app.mangahappiness.domain.services.SourceLifecycleBusinessService
import app.mangahappiness.domain.services.UserAdministrationBusinessService
import app.mangahappiness.server.routes.backups.backupErrors
import app.mangahappiness.server.routes.images.realTimeConversionErrors
import app.mangahappiness.server.routes.imports.chapterImportErrors
import app.mangahappiness.server.routes.library.chapterMaintenanceErrors
import app.mangahappiness.server.routes.logs.logErrors
import app.mangahappiness.server.routes.mihon.mihonErrors
import app.mangahappiness.server.routes.proxies.proxyErrors
import app.mangahappiness.server.routes.reader.readerErrors
import app.mangahappiness.server.routes.reader.readingProgressErrors
import app.mangahappiness.server.routes.readingapi.readingApiErrors
import app.mangahappiness.server.routes.runner.runnerErrors
import app.mangahappiness.server.routes.storage.storageErrors
import app.mangahappiness.server.routes.trackers.trackerErrors
import app.mangahappiness.server.security.RoutePolicy
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.http.content.HttpStatusCodeContent
import io.ktor.server.plugins.BadRequestException
import io.ktor.server.plugins.statuspages.StatusPagesConfig
import io.ktor.server.request.httpMethod
import kotlinx.serialization.Serializable
import org.slf4j.LoggerFactory
import java.time.Instant
import java.time.temporal.ChronoUnit

/**
 * Maps failures to responses without internal messages or stack traces. Server-side failures are
 * logged with the method, route and stable code only; the query string, which may carry search
 * text, and upstream messages stay out of the log.
 */
object ApiErrors {
    private val logger = LoggerFactory.getLogger(ApiErrors::class.java)

    /** The body the previous framework answered for routing and protocol errors (404, 405, 415, 500). */
    @Serializable
    data class FrameworkError(
        val timestamp: String,
        val status: Int,
        val error: String,
        val path: String,
    )

    suspend fun respond(
        call: ApplicationCall,
        status: HttpStatusCode,
        body: ApiError,
        cacheControl: String? = null,
    ) {
        if (status.value >= 500) logServerFailure(call, status, body.code, body.httpStatus)
        call.respondJson(ApiError.serializer(), body, status, cacheControl)
    }

    /** Logs a 5xx answer by method, path and code, never the query string or upstream messages. */
    fun logServerFailure(
        call: ApplicationCall,
        status: HttpStatusCode,
        code: String,
        upstreamStatus: Int? = null,
    ) {
        logger.warn(
            "{} {} answered {} {}{}",
            call.request.httpMethod.value,
            call.receivedPath(),
            status.value,
            code,
            upstreamStatus?.let { " (upstream HTTP $it)" }.orEmpty(),
        )
    }

    suspend fun framework(
        call: ApplicationCall,
        status: HttpStatusCode,
    ) {
        val body =
            FrameworkError(
                Instant.now().truncatedTo(ChronoUnit.MILLIS).toString(),
                status.value,
                status.description,
                call.applicationPath(),
            )
        call.respondJson(FrameworkError.serializer(), body, status)
    }

    /**
     * An unexpected failure for the log: the types of its causes and the place in the application it left,
     * never their messages, which may quote saved values.
     */
    internal fun describe(error: Throwable): String {
        val causes = generateSequence(error) { it.cause }.take(MAX_CAUSES).toList()
        val types = causes.joinToString(" < ") { it.javaClass.name }
        val place =
            causes.asReversed().firstNotNullOfOrNull { cause ->
                cause.stackTrace.firstOrNull { it.className.startsWith("app.mangahappiness.") }
            }
        return types + place?.let { " at ${it.fileName}:${it.lineNumber}" }.orEmpty()
    }

    private const val MAX_CAUSES = 5

    private fun invalid(): ApiError = ApiError("INVALID_REQUEST")

    fun StatusPagesConfig.install() {
        exception<RepositoryTestFailure> { call, error ->
            respond(call, HttpStatusCode.UnprocessableEntity, ApiError(error.code, httpStatus = error.httpStatus, message = error.message))
        }
        exception<DistributionFailure> { call, error ->
            respond(
                call,
                if (error.code ==
                    "REPOSITORY_HEADERS_UNAVAILABLE"
                ) {
                    HttpStatusCode.ServiceUnavailable
                } else {
                    HttpStatusCode.UnprocessableEntity
                },
                ApiError(error.code, httpStatus = error.httpStatus, message = error.message),
            )
        }
        exception<SourceManagementFailure> { call, error ->
            val status =
                when {
                    error.code.endsWith("NOT_FOUND") -> HttpStatusCode.NotFound
                    error.code == "INVALID_ARGUMENT" -> HttpStatusCode.BadRequest
                    error.code == SourceLifecycleBusinessService.SOURCE_NEEDS_NEWER_APP -> HttpStatusCode.UnprocessableEntity
                    error.code.startsWith("UNSUPPORTED_") || error.code.contains("INCOMPATIBLE") -> HttpStatusCode.UnprocessableEntity
                    else -> HttpStatusCode.Conflict
                }
            respond(call, status, ApiError(error.code, error.operationId))
        }
        exception<BrowserAccessFailure> { call, error ->
            respond(
                call,
                if (error.code == "INTERVENTION_EXPIRED") HttpStatusCode.Gone else HttpStatusCode.ServiceUnavailable,
                ApiError(error.code),
            )
        }
        exception<QueueFailure> { call, error ->
            respond(call, if (error.code.endsWith("NOT_FOUND")) HttpStatusCode.NotFound else HttpStatusCode.Conflict, ApiError(error.code))
        }
        exception<SourceFailure> {
            call,
            error,
            ->
            respond(call, sourceStatus(error.code), ApiError(error.code, httpStatus = error.httpStatus, pausedUntil = error.pausedUntil))
        }
        exception<AccountFailure> { call, error ->
            val status =
                when (error.code) {
                    AccountFailure.INVALID_CREDENTIALS, AccountFailure.UNAUTHENTICATED -> HttpStatusCode.Unauthorized

                    AccountFailure.FORBIDDEN -> HttpStatusCode.Forbidden

                    AccountFailure.TOO_MANY_ATTEMPTS -> HttpStatusCode.TooManyRequests

                    AccountFailure.USER_NOT_FOUND,
                    AccountFailure.API_KEY_NOT_FOUND,
                    AccountFailure.SESSION_NOT_FOUND,
                    -> HttpStatusCode.NotFound

                    AccountFailure.CURRENT_PASSWORD_INVALID, AccountFailure.INVALID_SECOND_FACTOR -> HttpStatusCode.UnprocessableEntity

                    else -> HttpStatusCode.Conflict
                }
            error.retryAfterSeconds?.let { call.response.headers.append(HttpHeaders.RetryAfter, it.toString()) }
            respond(call, status, ApiError(error.code, retryAfterSeconds = error.retryAfterSeconds), CacheControls.NO_STORE)
        }
        exception<AutomationFailure> { call, error ->
            respond(
                call,
                if (error.code.endsWith("NOT_FOUND")) HttpStatusCode.NotFound else HttpStatusCode.Conflict,
                ApiError(error.code),
                CacheControls.NO_STORE,
            )
        }
        exception<WebhookRuleViolation> { call, error ->
            respond(call, HttpStatusCode.BadRequest, ApiError(error.code, message = error.detail), CacheControls.NO_STORE)
        }
        exception<LibraryRuleViolation> {
            call,
            error,
            ->
            respond(call, HttpStatusCode.BadRequest, ApiError(error.code), CacheControls.NO_STORE)
        }
        exception<UserRuleViolation> { call, error ->
            respond(
                call,
                if (error.code ==
                    UserAdministrationBusinessService.LAST_ADMINISTRATOR
                ) {
                    HttpStatusCode.Conflict
                } else {
                    HttpStatusCode.BadRequest
                },
                ApiError(error.code),
                CacheControls.NO_STORE,
            )
        }
        exception<ReadingApiKeyRuleViolation> { call, error ->
            respond(call, HttpStatusCode.BadRequest, ApiError(error.code), CacheControls.NO_STORE)
        }
        exception<ReaderRuleViolation> {
            call,
            error,
            ->
            respond(call, HttpStatusCode.BadRequest, ApiError(error.code), CacheControls.NO_STORE)
        }
        // An invalid image format, quality or filter in the download settings.
        exception<ImageEncodingRuleViolation> { call, error ->
            respond(call, HttpStatusCode.UnprocessableEntity, ApiError(error.code), CacheControls.NO_STORE)
        }
        exception<InvalidRequest> { call, _ -> respond(call, HttpStatusCode.BadRequest, invalid(), CacheControls.NO_STORE) }
        exception<PayloadTooLarge> { call, _ ->
            respond(call, HttpStatusCode.PayloadTooLarge, ApiError("PAYLOAD_TOO_LARGE"), CacheControls.NO_STORE)
        }
        exception<IllegalArgumentException> { call, _ -> respond(call, HttpStatusCode.BadRequest, invalid(), CacheControls.NO_STORE) }
        exception<BadRequestException> { call, _ -> respond(call, HttpStatusCode.BadRequest, invalid(), CacheControls.NO_STORE) }
        exception<UnsupportedMediaType> { call, _ -> framework(call, HttpStatusCode.UnsupportedMediaType) }

        // Area failures with their own bodies, declared next to their routes.
        readerErrors()
        readingApiErrors()
        readingProgressErrors()
        trackerErrors()
        storageErrors()
        chapterImportErrors()
        mihonErrors()
        backupErrors()
        runnerErrors()
        proxyErrors()
        realTimeConversionErrors()
        logErrors()
        chapterMaintenanceErrors()

        exception<Throwable> { call, error ->
            // A client that leaves cancels its call; that is not a server failure.
            if (error is kotlinx.coroutines.CancellationException) throw error
            logger.error("{} {} failed: {}", call.request.httpMethod.value, call.receivedPath(), describe(error))
            framework(call, HttpStatusCode.InternalServerError)
        }
        // Only bare statuses (no route, no handler body) get the framework body; route answers keep theirs.
        status(HttpStatusCode.NotFound) { status -> if (content is HttpStatusCodeContent) framework(call, status) }
        status(HttpStatusCode.MethodNotAllowed) { status ->
            if (content !is HttpStatusCodeContent) return@status
            val allowed =
                runCatching {
                    RoutePolicy.methods(
                        call.applicationSegments(),
                    )
                }.getOrDefault(emptyList()).ifEmpty { listOf("GET") }
            call.response.headers.append(HttpHeaders.Allow, allowed.joinToString(", "))
            framework(call, status)
        }
    }

    fun sourceStatus(code: String): HttpStatusCode =
        when {
            code.endsWith("NOT_FOUND") -> {
                HttpStatusCode.NotFound
            }

            code.startsWith("STALE_") || code.endsWith("CONFLICT") || code.startsWith("MIGRATION_") ||
                code in setOf("LIBRARY_SOURCE_UNKNOWN", "SOURCE_NOT_INSTALLED", "SOURCE_UNAVAILABLE", "SOURCE_UNINSTALL_IN_PROGRESS") -> {
                HttpStatusCode.Conflict
            }

            code in setOf("INVALID_ARGUMENT", "QUERY_REQUIRED") -> {
                HttpStatusCode.BadRequest
            }

            code == "SOURCE_LIMITED" -> {
                HttpStatusCode.TooManyRequests
            }

            code in setOf("TIMEOUT", "CHALLENGE_SOLVER_TIMEOUT") -> {
                HttpStatusCode.GatewayTimeout
            }

            code in setOf("CATALOG_EXPIRED", "CATALOG_SUPERSEDED") -> {
                HttpStatusCode.Conflict
            }

            code in setOf("BROWSER_UNAVAILABLE", "CATALOG_CAPACITY", "RUNTIME_UNAVAILABLE", "INCOMPATIBLE_VERSION") -> {
                HttpStatusCode.ServiceUnavailable
            }

            else -> {
                HttpStatusCode.BadGateway
            }
        }
}
