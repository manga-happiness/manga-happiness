package app.mangahappiness.server.http

import app.mangahappiness.application.AccountFailure
import app.mangahappiness.application.models.AuthenticatedSession
import app.mangahappiness.application.models.ReadingClient
import app.mangahappiness.server.composition.ApplicationComponents
import app.mangahappiness.server.security.RequestAuthentication
import io.ktor.http.BadContentTypeFormatException
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.OutgoingContent
import io.ktor.server.application.Application
import io.ktor.server.application.ApplicationCall
import io.ktor.server.plugins.BadRequestException
import io.ktor.server.request.contentCharset
import io.ktor.server.request.contentType
import io.ktor.server.request.receiveChannel
import io.ktor.server.response.respond
import io.ktor.server.response.respondBytes
import io.ktor.util.AttributeKey
import io.ktor.utils.io.ByteWriteChannel
import io.ktor.utils.io.core.readText
import io.ktor.utils.io.readBuffer
import io.ktor.utils.io.writeFully
import kotlinx.coroutines.withContext
import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.serializer
import java.io.InputStream

/**
 * JSON of the application API. It reproduces what the API answered before Ktor: nulls and default
 * values are written, unknown request fields are ignored, a missing or null value for a field
 * without a nullable type is rejected, and so are fractional numbers for integer fields.
 */
val ApiJson: Json =
    Json {
        encodeDefaults = true
        explicitNulls = true
        ignoreUnknownKeys = true
        coerceInputValues = false
    }

/** The error body of every application failure; null fields are written. */
@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class ApiError(
    val code: String,
    val operationId: String? = null,
    val httpStatus: Int? = null,
    val message: String? = null,
    /** Seconds before another sign-in attempt is evaluated, for `TOO_MANY_ATTEMPTS`. */
    val retryAfterSeconds: Long? = null,
    /**
     * For `SERVER_BLOCKED`, when the source's pause of verifications ends; for `SOURCE_LIMITED`, when the site accepts
     * another attempt (epoch milliseconds).
     */
    val pausedUntil: Long? = null,
    /** The position of the refused entry, only when a list was sent. */
    @EncodeDefault(EncodeDefault.Mode.NEVER) val item: Int? = null,
)

/** Cache-Control values the API answers with. */
object CacheControls {
    const val NO_STORE = "no-store"
    const val NO_CACHE = "no-cache"
    const val NO_CACHE_PRIVATE = "no-cache, private"
    const val IMMUTABLE = "public, max-age=31536000, immutable"
}

/** A malformed request: answered `400 INVALID_REQUEST`, like a body or parameter that does not parse. */
class InvalidRequest : RuntimeException("INVALID_REQUEST")

/** A request body that is not JSON: answered `415` with the framework error body. */
class UnsupportedMediaType : RuntimeException("UNSUPPORTED_MEDIA_TYPE")

/** A JSON body larger than [JSON_BODY_LIMIT]: answered `413 PAYLOAD_TOO_LARGE`. */
class PayloadTooLarge : RuntimeException("PAYLOAD_TOO_LARGE")

/**
 * The most bytes a JSON body may have, public routes included. File uploads (chapter imports,
 * restores, covers, Mihon backups) read their bodies as streams and keep their own limits.
 */
const val JSON_BODY_LIMIT: Long = 1024 * 1024

internal val ComponentsKey = AttributeKey<ApplicationComponents>("app.mangahappiness.components")
internal val SessionKey = AttributeKey<AuthenticatedSession>("app.mangahappiness.session")
internal val ReadingClientKey = AttributeKey<ReadingClient>("app.mangahappiness.reading-client")

val Application.components: ApplicationComponents get() = attributes[ComponentsKey]

val ApplicationCall.components: ApplicationComponents get() = application.components

/** The session resolved by [RequestAuthentication]; only session routes have one. */
fun ApplicationCall.session(): AuthenticatedSession =
    attributes.getOrNull(SessionKey) ?: throw AccountFailure(AccountFailure.UNAUTHENTICATED)

/** The reading API client resolved by [RequestAuthentication]; only API key routes have one. */
fun ApplicationCall.readingClient(): ReadingClient =
    attributes.getOrNull(ReadingClientKey) ?: throw AccountFailure(AccountFailure.UNAUTHENTICATED)

/** Runs a synchronous use case on a virtual thread, never on a CIO thread. */
suspend fun <T> ApplicationCall.blocking(block: () -> T): T = withContext(components.blocking) { block() }

/** Sets a response header the engine considers unsafe (such as an exact `Content-Type`). */
fun ApplicationCall.rawHeader(
    name: String,
    value: String,
) = response.headers.append(name, value, safeOnly = false)

suspend fun <T> ApplicationCall.respondJson(
    serializer: KSerializer<T>,
    value: T,
    status: HttpStatusCode = HttpStatusCode.OK,
    cacheControl: String? = null,
    contentType: String = JSON,
) {
    cacheControl?.let { response.headers.append(HttpHeaders.CacheControl, it) }
    rawHeader(HttpHeaders.ContentType, contentType)
    respondBytes(ApiJson.encodeToString(serializer, value).encodeToByteArray(), status = status)
}

/** Answers [value] as JSON with exactly `Content-Type: application/json`. */
suspend inline fun <reified T> ApplicationCall.respondJson(
    value: T,
    status: HttpStatusCode = HttpStatusCode.OK,
    cacheControl: String? = null,
) = respondJson(serializer<T>(), value, status, cacheControl)

/** `200` with `Cache-Control: no-store`. */
suspend inline fun <reified T> ApplicationCall.respondFresh(value: T) = respondJson(value, cacheControl = CacheControls.NO_STORE)

/** [status] with an empty body and no content type (not replaced by the 404/405 framework body). */
suspend fun ApplicationCall.respondEmpty(
    status: HttpStatusCode,
    cacheControl: String? = null,
) {
    cacheControl?.let { response.headers.append(HttpHeaders.CacheControl, it) }
    respondBytes(ByteArray(0), status = status)
}

/** `204` without a body, optionally with a Cache-Control value. */
suspend fun ApplicationCall.respondNoContent(cacheControl: String? = null) {
    cacheControl?.let { response.headers.append(HttpHeaders.CacheControl, it) }
    respond(HttpStatusCode.NoContent)
}

/**
 * Reads the JSON body as [serializer]. A body sent without a JSON media type is `415`; one larger
 * than [JSON_BODY_LIMIT] is `413 PAYLOAD_TOO_LARGE`; an empty, malformed or mistyped body, and a
 * value its model rejects, are `400 INVALID_REQUEST`.
 */
suspend fun <T> ApplicationCall.receiveJson(serializer: KSerializer<T>): T {
    val type = runCatching { request.contentType() }.getOrNull()
    if (type == null || type == ContentType.Any || !isJson(type)) throw UnsupportedMediaType()
    val text = receiveBoundedText()
    return try {
        ApiJson.decodeFromString(serializer, text)
    } catch (_: SerializationException) {
        throw InvalidRequest()
    } catch (_: IllegalArgumentException) {
        throw InvalidRequest()
    }
}

suspend inline fun <reified T> ApplicationCall.receiveJson(): T = receiveJson(serializer<T>())

/**
 * An optional JSON body: absent or blank is null; otherwise it must be JSON and decode as
 * [serializer], like a required body, within the same [JSON_BODY_LIMIT].
 */
suspend fun <T> ApplicationCall.receiveOptionalJson(serializer: KSerializer<T>): T? {
    val text = receiveBoundedText()
    if (text.isBlank()) return null
    val type = runCatching { request.contentType() }.getOrNull()
    if (type == null || type == ContentType.Any || type.contentType != "application" ||
        !(type.contentSubtype == "json" || type.contentSubtype.endsWith("+json"))
    ) {
        throw UnsupportedMediaType()
    }
    return try {
        ApiJson.decodeFromString(serializer, text)
    } catch (_: SerializationException) {
        throw InvalidRequest()
    } catch (_: IllegalArgumentException) {
        throw InvalidRequest()
    }
}

/**
 * The body as text, decoded like `receiveText` (the declared charset, else UTF-8), reading at most
 * [JSON_BODY_LIMIT] bytes: a larger declared `Content-Length` is refused before anything is read,
 * and a body without one stops being read once it passes the limit.
 */
private suspend fun ApplicationCall.receiveBoundedText(): String {
    val declared = request.headers[HttpHeaders.ContentLength]?.trim()?.toLongOrNull()
    if (declared != null && declared > JSON_BODY_LIMIT) throw PayloadTooLarge()
    val charset =
        try {
            request.contentCharset() ?: Charsets.UTF_8
        } catch (cause: BadContentTypeFormatException) {
            throw BadRequestException("Illegal Content-Type format", cause)
        }
    val body = receiveChannel().readBuffer(JSON_BODY_LIMIT + 1)
    if (body.size > JSON_BODY_LIMIT) throw PayloadTooLarge()
    return body.readText(charset)
}

private fun isJson(type: ContentType): Boolean =
    (type.contentType == "application" && (type.contentSubtype == "json" || type.contentSubtype.endsWith("+json")))

/** A path parameter of the matched route. */
fun ApplicationCall.pathParameter(name: String): String = parameters[name] ?: throw InvalidRequest()

/** A query parameter, or null when absent. */
fun ApplicationCall.query(name: String): String? = request.queryParameters[name]

/** A required query parameter; missing is `400 INVALID_REQUEST`. */
fun ApplicationCall.requiredQuery(name: String): String = query(name) ?: throw InvalidRequest()

/** Every value of a repeated or comma-separated query parameter, as the previous framework bound lists. */
fun ApplicationCall.queryList(name: String): List<String> =
    request.queryParameters
        .getAll(name)
        .orEmpty()
        .flatMap { it.split(',') }
        .filter(String::isNotEmpty)

fun ApplicationCall.queryInt(
    name: String,
    default: Int,
): Int = query(name)?.let { it.trim().toIntOrNull() ?: throw InvalidRequest() } ?: default

fun ApplicationCall.queryLong(
    name: String,
    default: Long,
): Long = query(name)?.let { it.trim().toLongOrNull() ?: throw InvalidRequest() } ?: default

fun ApplicationCall.queryBoolean(
    name: String,
    default: Boolean,
): Boolean =
    when (query(name)?.trim()?.lowercase()) {
        null -> default
        "true", "on", "yes", "1" -> true
        "false", "off", "no", "0" -> false
        else -> throw InvalidRequest()
    }

/** An enum query parameter by constant name; an unknown value is `400 INVALID_REQUEST`. */
inline fun <reified E : Enum<E>> ApplicationCall.queryEnum(
    name: String,
    default: E,
): E = query(name)?.let { value -> enumValues<E>().firstOrNull { it.name == value.trim() } ?: throw InvalidRequest() } ?: default

/**
 * Streams the bytes of [input] with exactly [contentType], reading on a virtual thread with
 * backpressure from the client. The stream is always closed; a client that leaves cancels the copy.
 */
suspend fun ApplicationCall.respondStream(
    contentType: String,
    length: Long?,
    input: InputStream,
    status: HttpStatusCode = HttpStatusCode.OK,
) {
    val dispatcher = components.blocking
    var started = false
    try {
        rawHeader(HttpHeaders.ContentType, contentType)
        respond(
            object : OutgoingContent.WriteChannelContent() {
                override val contentLength: Long? = length
                override val status: HttpStatusCode = status

                override suspend fun writeTo(channel: ByteWriteChannel) {
                    started = true
                    input.use { stream ->
                        val buffer = ByteArray(STREAM_BUFFER)
                        while (true) {
                            val read = withContext(dispatcher) { stream.read(buffer) }
                            if (read < 0) break
                            channel.writeFully(buffer, 0, read)
                        }
                    }
                }
            },
        )
    } finally {
        if (!started) runCatching { input.close() }
    }
}

private const val STREAM_BUFFER = 64 * 1024

const val JSON = "application/json"
