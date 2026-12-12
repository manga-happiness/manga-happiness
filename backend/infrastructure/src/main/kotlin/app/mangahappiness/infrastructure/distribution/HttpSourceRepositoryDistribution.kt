package app.mangahappiness.infrastructure.distribution

import app.mangahappiness.application.DistributionFailure
import app.mangahappiness.application.RepositoryHeader
import app.mangahappiness.application.SourceRepositoryDistribution
import app.mangahappiness.application.models.OutboundNetworkRoute
import app.mangahappiness.application.models.RepositoryIndexDocument
import app.mangahappiness.infrastructure.http.OutboundClient
import app.mangahappiness.infrastructure.http.OutboundRouteChanged
import io.ktor.client.HttpClientConfig
import io.ktor.client.engine.HttpClientEngine
import io.ktor.client.network.sockets.ConnectTimeoutException
import io.ktor.client.plugins.HttpRequestTimeoutException
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.request.HttpRequestBuilder
import io.ktor.client.request.prepareGet
import io.ktor.client.request.url
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.HttpHeaders
import io.ktor.utils.io.ByteReadChannel
import io.ktor.utils.io.readAvailable
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.io.IOException
import java.io.InputStream
import java.io.InterruptedIOException
import java.io.OutputStream
import java.net.URI
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.time.Duration
import java.util.Locale
import kotlin.time.Duration.Companion.nanoseconds

class HttpSourceRepositoryDistribution(
    private val allowLocalHttp: Boolean = false,
    private val localIndexRoot: Path? = null,
    private val timeout: Duration = Duration.ofSeconds(30),
    private val maxIndexBytes: Int = 4 * 1024 * 1024,
    private val maxRedirects: Int = 5,
    engine: HttpClientEngine? = null,
    route: () -> OutboundNetworkRoute = { OutboundNetworkRoute.DIRECT },
) : SourceRepositoryDistribution,
    AutoCloseable {
    /**
     * Distribution client: no redirects followed by the client (each hop is checked here and
     * re-evaluates repository headers), no cookies, no authentication, no logging. [timeout] bounds
     * the connection and every request; each operation (redirects and body) shares one deadline.
     */
    private val client =
        OutboundClient(route, engine, configureJava = {
            protocolVersion = java.net.http.HttpClient.Version.HTTP_1_1
        }) {
            distribution()
        }
    private val parser = RepositoryIndexParser()

    override fun normalizeIndexUrl(url: String): String =
        if (url.trim().startsWith("file:", ignoreCase = true)) {
            val text = url.trim()
            val uri = localUri(text)
            val path = localPath(uri)
            path.toUri().toASCIIString().removeSuffix("/")
        } else {
            requestUrl(url).toString()
        }

    override fun validateHeaders(headers: List<RepositoryHeader>): List<RepositoryHeader> {
        if (headers.size > 32) invalidHeaders()
        val seen = mutableSetOf<String>()
        var bytes = 0
        return headers.map { header ->
            val name = header.name.trim()
            val value = header.value.trim()
            val key = name.lowercase(Locale.ROOT)
            if (name.length !in 1..128 ||
                !HEADER_NAME.matches(name) ||
                value.length > 8192 ||
                header.value.any { it != '\t' && it !in ' '..'~' && it !in '\u0080'..'\u00ff' } ||
                key in TRANSPORT_HEADERS ||
                !seen.add(key)
            ) {
                invalidHeaders()
            }
            bytes += name.length + value.toByteArray(Charsets.UTF_8).size
            if (bytes > 32_768) invalidHeaders()
            RepositoryHeader(name, value)
        }
    }

    override fun index(
        url: String,
        headers: List<RepositoryHeader>,
    ): RepositoryIndexDocument {
        val normalized = normalizeIndexUrl(url)
        val validated = validateHeaders(headers)
        val deadline = System.nanoTime() + timeout.toNanos()
        val bytes =
            if (normalized.startsWith("file:")) {
                readLocalIndex(normalized, deadline)
            } else {
                val index = requestUrl(normalized)
                download(index, index, validated, deadline) { response ->
                    if (contentLength(response) > maxIndexBytes) indexLimit()
                    readIndex(response.bodyAsChannel(), deadline)
                }
            }
        return parser.parse(bytes, normalized)
    }

    fun downloadPackage(
        url: String,
        repositoryUrl: String,
        headers: List<RepositoryHeader>,
        expectedBytes: Long,
        sha256: String,
        output: OutputStream,
        localIndexGitHubScope: String? = null,
        cancelled: () -> Boolean = { false },
    ) {
        if (expectedBytes !in 1..MAX_PACKAGE_BYTES || !SHA256.matches(sha256)) invalidPackage()
        val target = requestUrl(url)
        val origin = normalizeIndexUrl(repositoryUrl)
        val configured = validateHeaders(headers)
        val deadline = System.nanoTime() + timeout.toNanos()
        val scope =
            if (origin.startsWith("file:")) {
                target.takeIf { localIndexGitHubScope != null && githubContentsRepository(it) == localIndexGitHubScope }
            } else {
                requestUrl(origin)
            }
        download(target, scope, configured, deadline) { response ->
            val length = contentLength(response)
            if (length != -1L && length != expectedBytes) invalidPackage()
            val digest = MessageDigest.getInstance("SHA-256")
            val buffer = ByteArray(64 * 1024)
            var total = 0L
            val input = response.bodyAsChannel()
            while (true) {
                ensureActive(deadline)
                if (cancelled()) timedOut()
                val size = input.readAvailable(buffer, 0, buffer.size)
                if (size == -1) break
                total += size
                if (total > expectedBytes) invalidPackage()
                digest.update(buffer, 0, size)
                output.write(buffer, 0, size)
            }
            if (total != expectedBytes || java.util.HexFormat
                    .of()
                    .formatHex(digest.digest()) != sha256
            ) {
                invalidPackage()
            }
        }
    }

    override fun close() = client.close()

    fun refreshNetwork() = client.refresh()

    private fun requestUrl(input: String): DistributionUrl {
        val raw = input.trim()
        if (!HTTP_URL.containsMatchIn(raw)) invalidUrl()
        return checked(DistributionUrl.parse(raw) ?: invalidUrl())
    }

    private fun checked(url: DistributionUrl): DistributionUrl {
        if ((url.scheme != "https" && !(allowLocalHttp && url.host in LOOPBACK)) || url.hasCredentials || url.hasFragment) {
            invalidUrl()
        }
        return url
    }

    private fun localUri(input: String): URI =
        try {
            URI(input).also {
                if (it.scheme != "file" || it.rawAuthority != null || it.rawQuery != null || it.rawFragment != null ||
                    it.isOpaque || !it.path.startsWith("/")
                ) {
                    invalidLocal()
                }
            }
        } catch (_: java.net.URISyntaxException) {
            invalidLocal()
        }

    private fun localPath(uri: URI): Path {
        val configuredRoot = localIndexRoot ?: invalidLocal()
        val root = configuredRoot.toAbsolutePath().normalize()
        val path =
            try {
                Path.of(uri).normalize()
            } catch (_: IllegalArgumentException) {
                invalidLocal()
            }
        if (path.isRemote() || root.isRemote() || path == root || !path.startsWith(root)) invalidLocal()
        return path
    }

    private fun readLocalIndex(
        url: String,
        deadline: Long,
    ): ByteArray =
        try {
            ensureActive(deadline)
            val root = checkNotNull(localIndexRoot).toRealPath()
            val path = localPath(localUri(url)).toRealPath()
            if (root.isRemote() || path.isRemote() || path == root || !path.startsWith(root) || !Files.isRegularFile(path)) invalidLocal()
            if (Files.size(path) > maxIndexBytes) indexLimit()
            Files.newInputStream(path).use { readIndex(it, deadline) }
        } catch (_: InterruptedIOException) {
            timedOut()
        } catch (_: IOException) {
            throw DistributionFailure("HTTP_ERROR", "Local repository index is unavailable")
        }

    private fun readIndex(
        stream: InputStream,
        deadline: Long,
    ): ByteArray = readBounded(deadline) { buffer, length -> stream.read(buffer, 0, length) }

    private suspend fun readIndex(
        channel: ByteReadChannel,
        deadline: Long,
    ): ByteArray {
        val result = java.io.ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        while (true) {
            ensureActive(deadline)
            val count = channel.readAvailable(buffer, 0, minOf(buffer.size, maxIndexBytes - result.size() + 1))
            if (!accept(result, buffer, count)) return result.toByteArray()
        }
    }

    private inline fun readBounded(
        deadline: Long,
        read: (ByteArray, Int) -> Int,
    ): ByteArray {
        val result = java.io.ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        while (true) {
            ensureActive(deadline)
            val count = read(buffer, minOf(buffer.size, maxIndexBytes - result.size() + 1))
            if (!accept(result, buffer, count)) return result.toByteArray()
        }
    }

    /** Appends one read to [result] within the index limit; false at the end of the body. */
    private fun accept(
        result: java.io.ByteArrayOutputStream,
        buffer: ByteArray,
        count: Int,
    ): Boolean {
        if (count < 0) return false
        if (count > maxIndexBytes - result.size()) indexLimit()
        result.write(buffer, 0, count)
        return true
    }

    private fun HttpClientConfig<*>.distribution() {
        followRedirects = false
        expectSuccess = false
        install(HttpTimeout) {
            connectTimeoutMillis = timeout.toMillis()
            requestTimeoutMillis = timeout.toMillis()
        }
    }

    /**
     * Runs one distribution operation on the calling thread within [deadline]. Timeouts, the
     * deadline and interruption are cancellation; other transport failures are unavailability.
     */
    private fun <T> blocking(
        deadline: Long,
        action: suspend () -> T,
    ): T =
        try {
            runBlocking { withTimeout((deadline - System.nanoTime()).nanoseconds) { action() } }
        } catch (failure: DistributionFailure) {
            throw failure
        } catch (_: TimeoutCancellationException) {
            timedOut()
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            timedOut()
        } catch (_: CancellationException) {
            if (System.nanoTime() >= deadline || Thread.currentThread().isInterrupted) timedOut()
            throw DistributionFailure("HTTP_ERROR", "Distribution endpoint is unavailable")
        } catch (error: IOException) {
            if (error.isTimeout() || System.nanoTime() >= deadline || Thread.currentThread().isInterrupted) timedOut()
            throw DistributionFailure("HTTP_ERROR", "Distribution endpoint is unavailable")
        } catch (_: IllegalArgumentException) {
            throw DistributionFailure("HTTP_ERROR", "Distribution endpoint is unavailable")
        }

    private fun IOException.isTimeout(): Boolean =
        this is java.net.SocketTimeoutException || this is HttpRequestTimeoutException || this is ConnectTimeoutException

    /**
     * Sends one GET. A pooled keep-alive connection may have just been closed by the server (Node closes idle
     * connections after 5 s), which fails before any response arrives. Distribution requests are idempotent,
     * so that case gets one fresh attempt; timeouts, cancellation and failures after a response are not retried.
     */
    private suspend fun <T> execute(
        target: DistributionUrl,
        origin: DistributionUrl?,
        headers: List<RepositoryHeader>,
        deadline: Long,
        handle: suspend (HttpResponse) -> T,
    ): T {
        repeat(STALE_CONNECTION_ATTEMPTS - 1) {
            var answered = false
            try {
                return client.execute { http ->
                    http.prepareGet { distributionRequest(target, origin, headers) }.execute { response ->
                        answered = true
                        handle(response)
                    }
                }
            } catch (error: IOException) {
                if (answered || error.isTimeout() || error is OutboundRouteChanged || error is InterruptedIOException ||
                    Thread.currentThread().isInterrupted ||
                    System.nanoTime() >= deadline
                ) {
                    throw error
                }
            }
        }
        return client.execute { http ->
            http.prepareGet { distributionRequest(target, origin, headers) }.execute { handle(it) }
        }
    }

    private sealed interface Hop<out T> {
        data class Redirect(
            val target: DistributionUrl,
        ) : Hop<Nothing>

        data class Body<T>(
            val value: T,
        ) : Hop<T>
    }

    private fun <T> download(
        initial: DistributionUrl,
        origin: DistributionUrl?,
        headers: List<RepositoryHeader>,
        deadline: Long,
        read: suspend (HttpResponse) -> T,
    ): T =
        blocking(deadline) {
            var target = initial
            repeat(maxRedirects + 1) { redirects ->
                ensureActive(deadline)
                val hop =
                    execute(target, origin, headers, deadline) { response ->
                        val status = response.status.value
                        if (status in REDIRECT_CODES) {
                            val redirect =
                                response.headers
                                    .getAll(
                                        HttpHeaders.Location,
                                    )?.lastOrNull()
                                    ?.let { DistributionUrl.parse(it, target) }
                            if (redirects == maxRedirects || redirect == null) {
                                throw DistributionFailure("HTTP_ERROR", "Distribution redirect limit or target is invalid")
                            }
                            Hop.Redirect(checked(redirect))
                        } else {
                            if (status !in 200..299) {
                                throw DistributionFailure("HTTP_ERROR", "Distribution endpoint returned an error", status)
                            }
                            Hop.Body(read(response))
                        }
                    }
                when (hop) {
                    is Hop.Redirect -> target = hop.target
                    is Hop.Body -> return@blocking hop.value
                }
            }
            error("Distribution redirect loop did not terminate")
        }

    private fun contentLength(response: HttpResponse): Long =
        response.headers
            .getAll(HttpHeaders.ContentLength)
            ?.lastOrNull()
            ?.trim()
            ?.toLongOrNull() ?: -1L

    /** Fixed distribution headers, then the repository headers only while [target] stays in the repository scope. */
    private fun HttpRequestBuilder.distributionRequest(
        target: DistributionUrl,
        origin: DistributionUrl?,
        configured: List<RepositoryHeader>,
    ) {
        url(target.toString())
        val github = githubContentsRepository(target)
        headers.append(HttpHeaders.UserAgent, "MangaHappiness-Distribution/1")
        headers.append(
            HttpHeaders.Accept,
            if (github ==
                null
            ) {
                "application/json, application/octet-stream"
            } else {
                "application/vnd.github.raw+json"
            },
        )
        if (github != null) headers.append("X-GitHub-Api-Version", "2022-11-28")
        if (origin != null && inScope(target, origin, github)) {
            configured.forEach {
                headers.remove(it.name)
                headers.append(it.name, it.value)
            }
        }
    }

    private fun inScope(
        target: DistributionUrl,
        origin: DistributionUrl,
        github: String?,
    ): Boolean {
        if (target.scheme != origin.scheme || target.host != origin.host || target.port != origin.port) return false
        val scope = githubContentsRepository(origin)
        return if (scope != null) {
            github == scope
        } else {
            target.encodedPath.startsWith(origin.encodedPath.substringBeforeLast('/') + "/")
        }
    }

    private fun Path.isRemote(): Boolean = toString().startsWith("\\\\") || toString().startsWith("//")

    private fun ensureActive(deadline: Long) {
        if (Thread.currentThread().isInterrupted || System.nanoTime() >= deadline) timedOut()
    }

    private fun invalidUrl(): Nothing =
        throw DistributionFailure("INVALID_ARGUMENT", "Distribution requires HTTPS without credentials or fragments")

    private fun invalidLocal(): Nothing =
        throw DistributionFailure("INVALID_ARGUMENT", "Local index must be a file under the configured root")

    private fun invalidHeaders(): Nothing = throw DistributionFailure("INVALID_ARGUMENT", "Invalid repository HTTP headers")

    private fun indexLimit(): Nothing = throw DistributionFailure("INVALID_RESPONSE", "Distribution index exceeds its size limit")

    private fun timedOut(): Nothing = throw DistributionFailure("CANCELLED", "Distribution request was cancelled or timed out")

    private fun invalidPackage(): Nothing =
        throw DistributionFailure("INVALID_SOURCE_PACKAGE", "Package exceeds its limit or differs from its offer")

    private companion object {
        const val MAX_PACKAGE_BYTES = 32L * 1024 * 1024
        const val STALE_CONNECTION_ATTEMPTS = 2
        val SHA256 = Regex("[0-9a-f]{64}")
        val HTTP_URL = Regex("^https?:", RegexOption.IGNORE_CASE)
        val HEADER_NAME = Regex("[!#$%&'*+.^_`|~0-9A-Za-z-]+")
        val TRANSPORT_HEADERS =
            setOf(
                "host",
                "content-length",
                "connection",
                "transfer-encoding",
                "upgrade",
                "proxy-authorization",
                "proxy-connection",
                "te",
                "trailer",
                "keep-alive",
            )
        val REDIRECT_CODES = setOf(301, 302, 303, 307, 308)
        val LOOPBACK = setOf("localhost", "127.0.0.1", "::1")
    }
}
