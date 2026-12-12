package app.mangahappiness.infrastructure.trackers

import app.mangahappiness.application.models.OutboundNetworkRoute
import app.mangahappiness.infrastructure.http.OutboundClient
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.request.header
import io.ktor.client.request.prepareRequest
import io.ktor.client.request.setBody
import io.ktor.client.request.url
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.ContentType
import io.ktor.http.HttpMethod
import io.ktor.http.Parameters
import io.ktor.http.URLBuilder
import io.ktor.http.content.ByteArrayContent
import io.ktor.http.content.OutgoingContent
import io.ktor.http.formUrlEncode
import io.ktor.utils.io.readAvailable
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.io.ByteArrayOutputStream
import java.io.IOException

private const val CONNECT_TIMEOUT_MILLIS = 10_000L
private const val READ_TIMEOUT_MILLIS = 20_000L
private const val CALL_TIMEOUT_MILLIS = 30_000L

/**
 * Tracker HTTP: bounded timeouts, no redirects, no cookies (the cookie plugin is never installed)
 * and no logging of headers or bodies.
 */
fun trackerHttpClient(route: () -> OutboundNetworkRoute = { OutboundNetworkRoute.DIRECT }): OutboundClient =
    OutboundClient(route) {
        followRedirects = false
        expectSuccess = false
        install(HttpTimeout) {
            connectTimeoutMillis = CONNECT_TIMEOUT_MILLIS
            socketTimeoutMillis = READ_TIMEOUT_MILLIS
            requestTimeoutMillis = CALL_TIMEOUT_MILLIS
        }
    }

/** A tracker answer: its status, its `Retry-After` and at most `limit + 1` bytes of its body. */
internal class TrackerResponse(
    val code: Int,
    val retryAfter: String?,
    val body: ByteArray,
) {
    val isSuccessful: Boolean get() = code in 200..299
}

/**
 * One blocking request for the synchronous tracker ports. The body is read up to `limit + 1` bytes
 * so callers can tell an oversized answer apart; transport failures and the whole-call timeout
 * surface as [IOException].
 */
internal fun OutboundClient.exchange(
    method: HttpMethod,
    url: String,
    headers: Map<String, String>,
    body: OutgoingContent? = null,
    limit: Int,
): TrackerResponse =
    runBlocking {
        try {
            withTimeout(CALL_TIMEOUT_MILLIS) {
                execute { http ->
                    http
                        .prepareRequest {
                            this.method = method
                            url(url)
                            headers.forEach { (name, value) -> header(name, value) }
                            body?.let { setBody(it) }
                        }.execute { response ->
                            val channel = response.bodyAsChannel()
                            val bytes = ByteArrayOutputStream()
                            val buffer = ByteArray(BUFFER)
                            while (bytes.size() <= limit) {
                                val read = channel.readAvailable(buffer, 0, buffer.size)
                                if (read < 0) break
                                bytes.write(buffer, 0, read)
                            }
                            val all = bytes.toByteArray()
                            TrackerResponse(
                                response.status.value,
                                response.headers["Retry-After"],
                                if (all.size >
                                    limit + 1
                                ) {
                                    all.copyOf(limit + 1)
                                } else {
                                    all
                                },
                            )
                        }
                }
            }
        } catch (timeout: TimeoutCancellationException) {
            throw IOException("Tracker call timed out", timeout)
        }
    }

/** A form body with the fields in order, as `application/x-www-form-urlencoded`. */
internal fun formBody(fields: List<Pair<String, String>>): OutgoingContent =
    ByteArrayContent(
        Parameters
            .build {
                fields.forEach { (key, value) ->
                    append(key, value)
                }
            }.formUrlEncode()
            .toByteArray(),
        ContentType.Application.FormUrlEncoded,
    )

/** An address with query parameters appended and encoded. */
internal fun urlWith(
    base: String,
    vararg parameters: Pair<String, String>,
): String =
    URLBuilder(base)
        .apply { parameters.forEach { (key, value) -> this.parameters.append(key, value) } }
        .buildString()

private const val BUFFER = 8192
