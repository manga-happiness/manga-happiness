package app.mangahappiness.infrastructure.runtime.releases

import app.mangahappiness.application.models.RunnerReleaseRecord
import app.mangahappiness.application.stores.RunnerReleaseStore
import app.mangahappiness.domain.models.runner.RunnerReleaseState
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.ByteArrayOutputStream
import java.net.InetSocketAddress
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.Signature
import java.util.Base64
import java.util.HexFormat
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.zip.GZIPOutputStream

/**
 * A local GitHub Releases origin: `GET /repos/<repository>/releases` lists the published releases,
 * `/download/<tag>/<asset>` serves their assets, and [routes] may override any path (a redirect, a
 * rate limit). Every request path is recorded in [requests].
 */
internal class ReleaseOrigin : AutoCloseable {
    val keys: KeyPair = KeyPairGenerator.getInstance("Ed25519").generateKeyPair()
    val requests = CopyOnWriteArrayList<String>()
    val routes = ConcurrentHashMap<String, (HttpExchange) -> Unit>()
    private val releases = CopyOnWriteArrayList<Published>()
    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)

    val authority: String get() = "127.0.0.1:${server.address.port}"
    val base: String get() = "http://$authority"

    class Published(
        val tag: String,
        val manifest: ByteArray,
        val archiveName: String,
        val archive: ByteArray,
    )

    init {
        server.createContext("/") { exchange ->
            val path = exchange.requestURI.path
            requests += path
            try {
                val route = routes[path]
                when {
                    route != null -> route(exchange)
                    path == "/repos/$REPOSITORY/releases" -> respond(exchange, 200, list())
                    path.startsWith("/download/") -> asset(exchange, path.removePrefix("/download/"))
                    else -> respond(exchange, 404, ByteArray(0))
                }
            } finally {
                exchange.close()
            }
        }
        server.start()
    }

    /** Publishes [version] with a manifest signed by [signer] (the origin key by default). */
    fun publish(
        version: String,
        chromium: String = ">=140",
        node: String = ">=26.0.0",
        impit: String? = null,
        manifestVersions: List<Long> = listOf(1),
        contract: List<String> = listOf("1.0"),
        signer: KeyPair = keys,
        archive: ByteArray = archive(version),
        declaredSha256: String? = null,
    ): Published {
        val name = "runner-$version.tar.gz"
        val unsigned =
            buildJsonObject {
                put("version", version)
                put("contract", buildJsonArray { contract.forEach { add(JsonPrimitive(it)) } })
                put("manifestVersions", buildJsonArray { manifestVersions.forEach { add(JsonPrimitive(it)) } })
                put(
                    "engines",
                    buildJsonObject {
                        put("node", node)
                        put("chromium", chromium)
                        impit?.let { put("impit", it) }
                    },
                )
                put("archive", name)
                put("sha256", declaredSha256 ?: sha256(archive))
                put("bytes", archive.size)
            }
        val signature =
            Signature.getInstance("Ed25519").run {
                initSign(signer.private)
                update(RunnerReleaseManifests.signedBytes(unsigned))
                Base64.getEncoder().encodeToString(sign())
            }
        val manifest = JsonObject(unsigned + ("signature" to JsonPrimitive(signature))).toString().encodeToByteArray()
        return Published("runner-v$version", manifest, name, archive).also { releases.add(0, it) }
    }

    fun publicKeyPem(): String =
        "-----BEGIN PUBLIC KEY-----\n" + Base64.getMimeEncoder(64, "\n".toByteArray()).encodeToString(keys.public.encoded) +
            "\n-----END PUBLIC KEY-----\n"

    fun assetPath(
        published: Published,
        name: String,
    ) = "/download/${published.tag}/$name"

    private fun list(): ByteArray =
        JsonArray(
            releases.map { release ->
                buildJsonObject {
                    put("tag_name", release.tag)
                    put("draft", false)
                    put(
                        "assets",
                        buildJsonArray {
                            for (name in listOf(RunnerReleaseHttp.MANIFEST_ASSET, release.archiveName)) {
                                add(
                                    buildJsonObject {
                                        put("name", name)
                                        put("browser_download_url", "$base${assetPath(release, name)}")
                                    },
                                )
                            }
                        },
                    )
                }
            },
        ).toString().encodeToByteArray()

    private fun asset(
        exchange: HttpExchange,
        path: String,
    ) {
        val release = releases.firstOrNull { path.startsWith("${it.tag}/") } ?: return respond(exchange, 404, ByteArray(0))
        when (path.substringAfter('/')) {
            RunnerReleaseHttp.MANIFEST_ASSET -> respond(exchange, 200, release.manifest)
            release.archiveName -> respond(exchange, 200, release.archive)
            else -> respond(exchange, 404, ByteArray(0))
        }
    }

    override fun close() = server.stop(0)

    companion object {
        const val REPOSITORY = "manga/runner"

        fun respond(
            exchange: HttpExchange,
            status: Int,
            body: ByteArray,
            headers: Map<String, String> = emptyMap(),
        ) {
            headers.forEach { (name, value) -> exchange.responseHeaders.add(name, value) }
            exchange.sendResponseHeaders(status, if (body.isEmpty()) -1 else body.size.toLong())
            if (body.isNotEmpty()) exchange.responseBody.use { it.write(body) }
        }

        fun sha256(bytes: ByteArray): String = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes))

        /** The archive of a runner [version]: its entry point and its bundled SDK. */
        fun archive(version: String): ByteArray =
            archive(
                mapOf(
                    "runner/dist/composition/main.js" to "console.error('runner $version')\n".encodeToByteArray(),
                    "runner/node_modules/@manga-happiness/extractor-sdk/package.json" to "{}".encodeToByteArray(),
                ),
            )

        /** A runner release archive (deterministic gzip USTAR) with [files] by path. */
        fun archive(
            files: Map<String, ByteArray>,
            type: Char = '0',
        ): ByteArray {
            val tar = ByteArrayOutputStream()
            for ((name, data) in files) {
                val header = ByteArray(512)
                name.encodeToByteArray().copyInto(header, 0)

                fun octal(
                    offset: Int,
                    length: Int,
                    value: Long,
                ) = (value.toString(8).padStart(length - 1, '0') + "\u0000").encodeToByteArray().copyInto(header, offset)
                octal(100, 8, 0b110100100)
                octal(108, 8, 0)
                octal(116, 8, 0)
                octal(124, 12, data.size.toLong())
                octal(136, 12, 0)
                for (index in 148 until 156) header[index] = 32
                header[156] = type.code.toByte()
                "ustar\u0000".encodeToByteArray().copyInto(header, 257)
                "00".encodeToByteArray().copyInto(header, 263)
                val checksum = header.sumOf { it.toInt() and 255 }
                (checksum.toString(8).padStart(6, '0') + "\u0000 ").encodeToByteArray().copyInto(header, 148)
                tar.write(header)
                tar.write(data)
                tar.write(ByteArray((512 - data.size % 512) % 512))
            }
            tar.write(ByteArray(1024))
            val gzip = ByteArrayOutputStream()
            GZIPOutputStream(gzip).use { it.write(tar.toByteArray()) }
            return gzip.toByteArray()
        }
    }
}

/** An in-memory [RunnerReleaseStore] with the same rules as the SQLite adapter. */
internal class MemoryRunnerReleaseStore : RunnerReleaseStore {
    private val records = mutableListOf<RunnerReleaseRecord>()

    @Synchronized override fun releases(): List<RunnerReleaseRecord> = records.toList()

    @Synchronized override fun add(
        version: String,
        sha256: String,
        now: Long,
    ) {
        if (records.none { it.sha256 == sha256 }) records += RunnerReleaseRecord(version, sha256, RunnerReleaseState.AVAILABLE, now)
    }

    @Synchronized override fun activate(
        sha256: String?,
        now: Long,
    ) {
        val current = records.firstOrNull { it.state == RunnerReleaseState.ACTIVE }
        if (current?.sha256 == sha256) return
        if (current != null) replace(current.copy(state = RunnerReleaseState.AVAILABLE))
        if (sha256 != null) {
            val target = records.single { it.sha256 == sha256 && it.state == RunnerReleaseState.AVAILABLE }
            replace(target.copy(state = RunnerReleaseState.ACTIVE, activatedAt = now, previousSha256 = current?.sha256))
        }
    }

    @Synchronized override fun markWorked(
        sha256: String,
        now: Long,
    ) {
        records.firstOrNull { it.sha256 == sha256 && it.workedAt == null }?.let { replace(it.copy(workedAt = now)) }
    }

    @Synchronized override fun reject(
        sha256: String,
        reason: String,
        now: Long,
    ) {
        records.firstOrNull { it.sha256 == sha256 }?.let {
            replace(it.copy(state = RunnerReleaseState.REJECTED, rejectedAt = now, rejectionReason = reason))
        }
    }

    private fun replace(record: RunnerReleaseRecord) {
        records[records.indexOfFirst { it.sha256 == record.sha256 }] = record
    }
}
