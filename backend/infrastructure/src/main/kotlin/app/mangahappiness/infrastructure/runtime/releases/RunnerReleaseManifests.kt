package app.mangahappiness.infrastructure.runtime.releases

import app.mangahappiness.application.RunnerReleaseFailure
import app.mangahappiness.domain.models.runner.RunnerEngines
import app.mangahappiness.domain.models.runner.RunnerReleaseManifest
import app.mangahappiness.domain.models.runner.RunnerVersion
import app.mangahappiness.domain.models.runner.RunnerVersionRange
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.longOrNull
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.file.Files
import java.nio.file.Path
import java.security.GeneralSecurityException
import java.security.KeyFactory
import java.security.PublicKey
import java.security.Signature
import java.security.spec.X509EncodedKeySpec
import java.util.Base64

/**
 * `runner-release.json`: parsing, the canonical bytes its Ed25519 signature covers (the manifest
 * without `signature`, keys sorted recursively, compact JSON, as `scripts/runner-release.mjs`
 * signs it) and the image files that verify releases.
 */
object RunnerReleaseManifests {
    private val SHA256 = Regex("^[0-9a-f]{64}$")
    private val LEVEL = Regex("^[0-9]{1,4}\\.[0-9]{1,5}$")
    private const val MAX_ARCHIVE_BYTES = 64L * 1024 * 1024
    private const val MAX_LIST = 64

    /** A parsed manifest and its JSON document. */
    data class Parsed(
        val manifest: RunnerReleaseManifest,
        val document: JsonObject,
    )

    /** The manifest in [bytes]; fails with [RunnerReleaseFailure.INVALID_MANIFEST] on any doubt. */
    fun parse(bytes: ByteArray): Parsed {
        val document =
            try {
                Json.parseToJsonElement(utf8(bytes)) as? JsonObject
            } catch (_: SerializationException) {
                null
            } ?: invalid()
        val engines = document["engines"] as? JsonObject ?: invalid()
        val archive = text(document, "archive")
        if (!archive.matches(Regex("^runner-[0-9A-Za-z.+-]{1,64}\\.tar\\.gz$"))) invalid()
        val sha256 = text(document, "sha256")
        if (!SHA256.matches(sha256)) invalid()
        val bytesValue = (document["bytes"] as? JsonPrimitive)?.takeIf { !it.isString }?.longOrNull ?: invalid()
        if (bytesValue !in 1..MAX_ARCHIVE_BYTES) invalid()
        val manifest =
            RunnerReleaseManifest(
                version = RunnerVersion.semantic(text(document, "version")) ?: invalid(),
                contract = list(document["contract"]).map { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content ?: invalid() },
                manifestVersions =
                    list(document["manifestVersions"]).map {
                        (it as? JsonPrimitive)?.takeIf { p -> !p.isString }?.longOrNull?.takeIf { v -> v >= 1 } ?: invalid()
                    },
                node = RunnerVersionRange.parse(text(engines, "node")) ?: invalid(),
                chromium = RunnerVersionRange.parse(text(engines, "chromium")) ?: invalid(),
                archive = archive,
                sha256 = sha256,
                bytes = bytesValue,
                impit = engines["impit"]?.let { RunnerVersionRange.parse(text(engines, "impit")) ?: invalid() },
            )
        if (manifest.contract.isEmpty() || manifest.contract.any { !LEVEL.matches(it) } || manifest.manifestVersions.isEmpty()) invalid()
        return Parsed(manifest, document)
    }

    /** The bytes the signature covers: [document] without `signature`, keys sorted at every level. */
    fun signedBytes(document: JsonObject): ByteArray = sorted(JsonObject(document - "signature")).toString().encodeToByteArray()

    /** Whether the `signature` of [document] is a valid Ed25519 signature of its canonical bytes by [key]. */
    fun verify(
        document: JsonObject,
        key: PublicKey,
    ): Boolean {
        val encoded = (document["signature"] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return false
        return try {
            val signature = Base64.getDecoder().decode(encoded)
            Signature.getInstance("Ed25519").run {
                initVerify(key)
                update(signedBytes(document))
                verify(signature)
            }
        } catch (_: IllegalArgumentException) {
            false
        } catch (_: GeneralSecurityException) {
            false
        }
    }

    /** The Ed25519 public key (SPKI PEM) in [file], or null when the file is absent or not such a key. */
    fun publicKey(file: Path): PublicKey? {
        if (!Files.isRegularFile(file)) return null
        return try {
            val pem = Files.readString(file)
            val body =
                pem
                    .substringAfter("-----BEGIN PUBLIC KEY-----", "")
                    .substringBefore("-----END PUBLIC KEY-----", "")
                    .filterNot(Char::isWhitespace)
            if (body.isEmpty()) return null
            KeyFactory.getInstance("Ed25519").generatePublic(X509EncodedKeySpec(Base64.getDecoder().decode(body)))
        } catch (_: java.io.IOException) {
            null
        } catch (_: IllegalArgumentException) {
            null
        } catch (_: GeneralSecurityException) {
            null
        }
    }

    /** The image's engines from `runner-engines.json`, or null when absent or unreadable. */
    fun engines(file: Path): RunnerEngines? {
        if (!Files.isRegularFile(file)) return null
        return try {
            val document = Json.parseToJsonElement(Files.readString(file)) as? JsonObject ?: return null
            RunnerEngines(
                RunnerVersion.parse(text(document, "node")) ?: return null,
                RunnerVersion.parse(text(document, "chromium")) ?: return null,
                document["impit"]?.let { RunnerVersion.parse(text(document, "impit")) ?: return null },
            )
        } catch (_: java.io.IOException) {
            null
        } catch (_: SerializationException) {
            null
        } catch (_: RunnerReleaseFailure) {
            null
        }
    }

    /** The `version` of the bundled runner's manifest in [file], or null. */
    fun bundledVersion(file: Path): String? {
        if (!Files.isRegularFile(file)) return null
        return try {
            val document = Json.parseToJsonElement(Files.readString(file)) as? JsonObject ?: return null
            (document["version"] as? JsonPrimitive)?.content?.let(RunnerVersion::semantic)?.text
        } catch (_: java.io.IOException) {
            null
        } catch (_: SerializationException) {
            null
        }
    }

    private fun sorted(element: JsonElement): JsonElement =
        when (element) {
            is JsonObject -> JsonObject(element.keys.sorted().associateWith { sorted(element.getValue(it)) })
            is JsonArray -> JsonArray(element.map(::sorted))
            else -> element
        }

    private fun list(element: JsonElement?): JsonArray = (element as? JsonArray)?.takeIf { it.size <= MAX_LIST } ?: invalid()

    private fun text(
        document: JsonObject,
        name: String,
    ): String = (document[name] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: invalid()

    private fun utf8(bytes: ByteArray): String =
        try {
            Charsets.UTF_8
                .newDecoder()
                .decode(ByteBuffer.wrap(bytes))
                .toString()
        } catch (_: CharacterCodingException) {
            invalid()
        }

    private fun invalid(): Nothing = throw RunnerReleaseFailure(RunnerReleaseFailure.INVALID_MANIFEST)
}
