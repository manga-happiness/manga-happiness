package app.mangahappiness.infrastructure.runtime.releases

import app.mangahappiness.application.RunnerReleaseFailure
import app.mangahappiness.application.models.OutboundNetworkRoute
import app.mangahappiness.infrastructure.http.OutboundClient
import io.ktor.client.engine.HttpClientEngine
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.request.header
import io.ktor.client.request.prepareGet
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.HttpHeaders
import io.ktor.utils.io.readAvailable
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import org.slf4j.LoggerFactory
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.OutputStream
import java.net.URI
import java.net.URISyntaxException
import java.time.Duration
import kotlin.time.Duration.Companion.milliseconds

/**
 * The runner release HTTP client: the GitHub Releases API of the configured repository and the
 * release assets. It sends no credentials and keeps no cookies; every request starts on an origin
 * host and follows redirects only to an asset host, checking each hop again, with no headers on
 * asset hosts. Bodies are bounded. When the unauthenticated API limit is reached (403/429 with
 * the rate-limit or `Retry-After` headers), nothing is sent to the origin until the reset.
 */
class RunnerReleaseHttp(
    private val configuration: RunnerReleaseConfiguration,
    private val clock: () -> Long = System::currentTimeMillis,
    private val timeout: Duration = Duration.ofSeconds(60),
    engine: HttpClientEngine? = null,
    route: () -> OutboundNetworkRoute = { OutboundNetworkRoute.DIRECT },
) : AutoCloseable {
    private val client =
        OutboundClient(route, engine, configureJava = {
            protocolVersion = java.net.http.HttpClient.Version.HTTP_1_1
        }) {
            configure()
        }

    @Volatile private var blockedUntil = 0L

    /** Published, non-draft `runner-v*` releases with a `runner-release.json` asset, as the origin lists them. */
    fun releases(): List<PublishedRunnerRelease> {
        val list = URI("${configuration.apiBase.toString().trimEnd('/')}/repos/${configuration.repository}/releases?per_page=$PAGE_SIZE")
        val body = bytes(list, MAX_LIST_BYTES, api = true)
        val releases =
            try {
                Json.parseToJsonElement(body.decodeToString()) as? JsonArray
            } catch (_: SerializationException) {
                null
            } ?: throw RunnerReleaseFailure(RunnerReleaseFailure.ORIGIN_UNAVAILABLE)
        return releases.mapNotNull { element ->
            val release = element as? JsonObject ?: return@mapNotNull null
            val tag = (release["tag_name"] as? JsonPrimitive)?.content ?: return@mapNotNull null
            if (!tag.startsWith(TAG_PREFIX) || (release["draft"] as? JsonPrimitive)?.booleanOrNull == true) return@mapNotNull null
            val assets =
                (release["assets"] as? JsonArray)
                    .orEmpty()
                    .mapNotNull { asset ->
                        val name = ((asset as? JsonObject)?.get("name") as? JsonPrimitive)?.content ?: return@mapNotNull null
                        val url = (asset["browser_download_url"] as? JsonPrimitive)?.content ?: return@mapNotNull null
                        val uri = runCatching { URI(url) }.getOrNull()?.takeIf(::originUrl) ?: return@mapNotNull null
                        name to uri
                    }.toMap()
            assets[MANIFEST_ASSET]?.let { PublishedRunnerRelease(tag, it, assets) }
        }
    }

    /** The whole body of [url], at most [limit] bytes. */
    fun bytes(
        url: URI,
        limit: Long,
        api: Boolean = false,
    ): ByteArray {
        val output = ByteArrayOutputStream()
        fetch(url, api) { response -> copy(response, limit, null, output) }
        return output.toByteArray()
    }

    /** Streams exactly [expected] bytes of [url] into [output]; a longer or shorter body fails. */
    fun download(
        url: URI,
        expected: Long,
        output: OutputStream,
    ) {
        fetch(url, api = false) { response -> copy(response, expected, expected, output) }
    }

    override fun close() = client.close()

    fun refreshNetwork() = client.refresh()

    private fun io.ktor.client.HttpClientConfig<*>.configure() {
        followRedirects = false
        expectSuccess = false
        install(HttpTimeout) {
            connectTimeoutMillis = timeout.toMillis()
            requestTimeoutMillis = timeout.toMillis()
        }
    }

    private fun fetch(
        initial: URI,
        api: Boolean,
        read: suspend (HttpResponse) -> Unit,
    ) {
        if (!originUrl(initial)) throw RunnerReleaseFailure(RunnerReleaseFailure.REDIRECT_REFUSED)
        val blocked = blockedUntil
        if (clock() < blocked) throw RunnerReleaseFailure(RunnerReleaseFailure.RATE_LIMITED, blocked)
        try {
            runBlocking {
                withTimeout(timeout.toMillis().milliseconds) {
                    client.execute { http ->
                        var target = initial
                        var onOrigin = true
                        repeat(MAX_REDIRECTS + 1) {
                            val next =
                                http
                                    .prepareGet(target.toString()) {
                                        // Only the origin gets identifying headers; asset hosts get none.
                                        if (onOrigin) {
                                            header(HttpHeaders.UserAgent, USER_AGENT)
                                            if (api) header(HttpHeaders.Accept, "application/vnd.github+json")
                                        }
                                    }.execute { response ->
                                        val status = response.status.value
                                        rateLimit(response)
                                        when {
                                            status in REDIRECTS -> {
                                                redirect(target, response)
                                            }

                                            status == 200 -> {
                                                read(response)
                                                null
                                            }

                                            status == 403 || status == 429 -> {
                                                throw limited(response) ?: RunnerReleaseFailure(RunnerReleaseFailure.ORIGIN_UNAVAILABLE)
                                            }

                                            else -> {
                                                throw RunnerReleaseFailure(RunnerReleaseFailure.ORIGIN_UNAVAILABLE)
                                            }
                                        }
                                    } ?: return@execute
                            target = next
                            onOrigin = false
                        }
                        throw RunnerReleaseFailure(RunnerReleaseFailure.REDIRECT_REFUSED)
                    }
                }
            }
        } catch (failure: RunnerReleaseFailure) {
            throw failure
        } catch (_: CancellationException) {
            throw RunnerReleaseFailure(RunnerReleaseFailure.ORIGIN_UNAVAILABLE)
        } catch (_: IOException) {
            throw RunnerReleaseFailure(RunnerReleaseFailure.ORIGIN_UNAVAILABLE)
        } catch (_: IllegalArgumentException) {
            throw RunnerReleaseFailure(RunnerReleaseFailure.ORIGIN_UNAVAILABLE)
        }
    }

    /** The checked target of a redirect: an asset host over the allowed scheme, without credentials. */
    private fun redirect(
        current: URI,
        response: HttpResponse,
    ): URI {
        val location =
            response.headers.getAll(HttpHeaders.Location)?.singleOrNull()
                ?: throw RunnerReleaseFailure(RunnerReleaseFailure.REDIRECT_REFUSED)
        val target =
            try {
                current.resolve(URI(location))
            } catch (_: URISyntaxException) {
                throw RunnerReleaseFailure(RunnerReleaseFailure.REDIRECT_REFUSED)
            } catch (_: IllegalArgumentException) {
                throw RunnerReleaseFailure(RunnerReleaseFailure.REDIRECT_REFUSED)
            }
        if (!allowed(target, configuration.assetHosts)) {
            logger.warn("Refused a runner release redirect to another host")
            throw RunnerReleaseFailure(RunnerReleaseFailure.REDIRECT_REFUSED)
        }
        return target
    }

    private fun originUrl(url: URI): Boolean = allowed(url, configuration.originHosts)

    private fun allowed(
        url: URI,
        hosts: Set<String>,
    ): Boolean {
        val scheme = url.scheme?.lowercase()
        val secure = scheme == "https" || (configuration.allowHttp && scheme == "http")
        val authority = url.rawAuthority?.lowercase() ?: return false
        return secure && url.rawUserInfo == null && url.host != null && authority in hosts
    }

    /** Records an exhausted limit reported by any answer, so the next request waits for the reset. */
    private fun rateLimit(response: HttpResponse) {
        if (response.headers[REMAINING] == "0") {
            response.headers[RESET]?.toLongOrNull()?.let { reset -> blockedUntil = maxOf(blockedUntil, reset * 1000) }
        }
    }

    private fun limited(response: HttpResponse): RunnerReleaseFailure? {
        val retryAfter = response.headers[HttpHeaders.RetryAfter]?.toLongOrNull()?.let { clock() + it * 1000 }
        val reset =
            response.headers[RESET]
                ?.toLongOrNull()
                ?.takeIf { response.headers[REMAINING] == "0" }
                ?.let { it * 1000 }
        val until = listOfNotNull(retryAfter, reset).maxOrNull() ?: return null
        blockedUntil = maxOf(blockedUntil, until)
        logger.info("Runner release origin rate limit reached; waiting until its reset")
        return RunnerReleaseFailure(RunnerReleaseFailure.RATE_LIMITED, blockedUntil)
    }

    private suspend fun copy(
        response: HttpResponse,
        limit: Long,
        exact: Long?,
        output: OutputStream,
    ) {
        val declared = response.headers[HttpHeaders.ContentLength]?.toLongOrNull()
        if (declared != null && (declared > limit || (exact != null && declared != exact))) {
            throw RunnerReleaseFailure(if (exact != null) RunnerReleaseFailure.INVALID_HASH else RunnerReleaseFailure.INVALID_MANIFEST)
        }
        val channel = response.bodyAsChannel()
        val buffer = ByteArray(BUFFER)
        var total = 0L
        while (true) {
            val count = channel.readAvailable(buffer, 0, buffer.size)
            if (count == -1) break
            total += count
            if (total > limit) {
                throw RunnerReleaseFailure(if (exact != null) RunnerReleaseFailure.INVALID_HASH else RunnerReleaseFailure.INVALID_MANIFEST)
            }
            output.write(buffer, 0, count)
        }
        if (exact != null && total != exact) throw RunnerReleaseFailure(RunnerReleaseFailure.INVALID_HASH)
    }

    companion object {
        const val TAG_PREFIX = "runner-v"
        const val MANIFEST_ASSET = "runner-release.json"
        const val MAX_MANIFEST_BYTES = 64L * 1024
        private const val MAX_LIST_BYTES = 4L * 1024 * 1024
        private const val PAGE_SIZE = 30
        private const val MAX_REDIRECTS = 5
        private const val BUFFER = 64 * 1024
        private const val USER_AGENT = "manga-happiness-runner-updates"
        private const val REMAINING = "x-ratelimit-remaining"
        private const val RESET = "x-ratelimit-reset"
        private val REDIRECTS = setOf(301, 302, 303, 307, 308)
        private val logger = LoggerFactory.getLogger(RunnerReleaseHttp::class.java)
    }
}
