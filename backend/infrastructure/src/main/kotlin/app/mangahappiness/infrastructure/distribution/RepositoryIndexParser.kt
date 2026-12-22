package app.mangahappiness.infrastructure.distribution

import app.mangahappiness.application.DistributionFailure
import app.mangahappiness.application.models.RepositoryCatalog
import app.mangahappiness.application.models.RepositoryIndexDocument
import app.mangahappiness.domain.models.source.AvailableSource
import app.mangahappiness.domain.models.source.SourceCodeVersion
import app.mangahappiness.domain.models.source.SourceDescriptor
import app.mangahappiness.domain.models.source.SourcePackageReference
import app.mangahappiness.domain.services.SourceLifecycleBusinessService
import app.mangahappiness.domain.services.UpstreamSourceIdBusinessService
import app.mangahappiness.infrastructure.json.JsonValues
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException

class RepositoryIndexParser {
    fun parse(
        bytes: ByteArray,
        repositoryUrl: String,
    ): RepositoryIndexDocument {
        val index =
            try {
                val json =
                    Charsets.UTF_8
                        .newDecoder()
                        .decode(ByteBuffer.wrap(bytes))
                        .toString()
                        .removePrefix("\uFEFF")
                DistributionJson.parse(json)
            } catch (_: CharacterCodingException) {
                invalidIndex("Repository response is not UTF-8")
            } catch (_: SerializationException) {
                invalidIndex("Repository response is not valid JSON")
            }
        if (index !is JsonObject) invalidIndex("Expected a repository index object")
        if (contract(index["indexVersion"]) != SUPPORTED_VERSION) incompatible()
        val name = index["name"]
        if (!name.isText || name.asText().let { it.isBlank() || it.length > 160 || '\r' in it || '\n' in it }) {
            invalidIndex("Repository name must be nonempty text of at most 160 characters")
        }
        val entries = index["sources"]
        if (entries !is JsonArray || entries.size > 10_000) invalidIndex("Expected a bounded array of source offers")

        val ids = mutableSetOf<String>()
        val shared = SharedPackages()
        val publicOffers = mutableListOf<JsonObject>()
        val offers =
            entries.map { entry ->
                if (entry !is JsonObject) invalidIndex("Expected a source offer object")
                val manifest = entry["manifest"]
                val descriptor = descriptor(manifest)
                if (!ids.add(descriptor.id)) invalidIndex("Conflicting offers for source ID")
                manifest as JsonObject
                val manifestVersion = contract(manifest["manifestVersion"])
                val archive = entry["package"]
                if (archive !is JsonObject) invalidPackage()
                val packageVersion = contract(archive["packageVersion"])
                val url = packageUrl(archive["url"])
                val size = safePositiveInteger(archive["bytes"]) ?: invalidPackage()
                val hash = archive["sha256"]
                if (!hash.isText || !HASH.matches(hash.asText())) invalidPackage()
                shared.add(
                    SharedPackages.Declaration(packageVersion, url, size, hash.asText(), descriptor.version, manifest.text("entrypoint")),
                )
                val packageDocument =
                    JsonValues.element(mapOf("packageVersion" to packageVersion, "url" to url, "bytes" to size, "sha256" to hash.asText()))
                val offer = JsonObject(mapOf("manifest" to manifest, "package" to packageDocument))
                publicOffers.add(offer)
                val compatible =
                    manifestVersion == SUPPORTED_VERSION &&
                        packageVersion in SUPPORTED_PACKAGE_VERSIONS
                AvailableSource(
                    descriptor,
                    manifestVersion,
                    packageVersion,
                    hash.asText(),
                    size,
                    compatible,
                    if (compatible) null else "INCOMPATIBLE_SOURCE_CONTRACT",
                    false,
                    SourcePackageReference(DistributionJson.print(JsonObject(offer + ("repositoryUrl" to JsonPrimitive(repositoryUrl))))),
                    manifest["nsfw"].asBoolean(),
                )
            }
        val scopedOffers =
            if (repositoryUrl.startsWith("file:")) {
                val repositories =
                    publicOffers
                        .mapNotNull { offer ->
                            DistributionUrl
                                .parse(offer["package"].field("url").asText())
                                ?.let(::githubContentsRepository)
                        }.toSet()
                val scope = repositories.singleOrNull()
                if (scope == null) {
                    offers
                } else {
                    offers.map { offer ->
                        val reference = DistributionJson.parse(offer.reference.json) as JsonObject
                        val scoped = JsonObject(reference + ("localIndexGitHubScope" to JsonPrimitive(scope)))
                        offer.copy(reference = SourcePackageReference(DistributionJson.print(scoped)))
                    }
                }
            } else {
                offers
            }
        val title = name.asText().trim()
        val document =
            DistributionJson.print(
                JsonObject(
                    mapOf(
                        "indexVersion" to JsonPrimitive(SUPPORTED_VERSION),
                        "name" to JsonPrimitive(title),
                        "sources" to JsonArray(publicOffers),
                    ),
                ),
            )
        return RepositoryIndexDocument(RepositoryCatalog(title, scopedOffers), document)
    }

    internal fun descriptor(manifest: JsonElement?): SourceDescriptor {
        if (manifest !is JsonObject) invalidManifest()
        val id = manifest.text("id")
        if (!SOURCE_ID.matches(id) || id == "unknown") invalidManifest()
        val version = manifest.text("version")
        if (!SourceCodeVersion.isValid(version)) invalidManifest()
        val minimumSdk = if ("minimumSdk" in manifest) manifest.text("minimumSdk") else null
        if (minimumSdk != null && (!SourceCodeVersion.isValid(minimumSdk) || '-' in minimumSdk.substringBefore('+'))) invalidManifest()
        val entrypoint = manifest.text("entrypoint")
        if (!(entrypoint.endsWith(".js") || entrypoint.endsWith(".mjs")) || !isPackagePath(entrypoint)) {
            invalidManifest()
        }
        if ("nsfw" in manifest && !manifest["nsfw"].isBooleanValue) invalidManifest()
        var upstreamSourceId: String? = null
        if ("upstream" in manifest) {
            val upstream = manifest["upstream"]
            if (upstream !is JsonObject) invalidManifest()
            listOf("repository", "revision", "path", "license").forEach { upstream.text(it) }
            if ("sourceId" in upstream) upstreamSourceId = upstream.text("sourceId")
        }
        val accepted =
            if ("acceptedUpstreamSourceIds" in manifest) {
                val ids = manifest["acceptedUpstreamSourceIds"] as? JsonArray ?: invalidManifest()
                ids
                    .map { if (it.isText) it.asText() else invalidManifest() }
                    .also { if (!UpstreamSourceIdBusinessService.validAccepted(it, upstreamSourceId)) invalidManifest() }
            } else {
                emptyList()
            }
        val capabilities = manifest["capabilities"]
        if (capabilities !is JsonObject || CAPABILITIES.any { !capabilities[it].isBooleanValue }) invalidManifest()
        val identity = capabilities["upstreamIdentity"]
        if (identity != null && (!identity.isText || identity.asText() !in SourceDescriptor.UPSTREAM_IDENTITY_MODES)) invalidManifest()
        if ("browserAutomation" in capabilities && !capabilities["browserAutomation"].isBooleanValue) invalidManifest()
        val flags = capabilities.filterValues { it.isBooleanValue }.mapValues { (_, value) -> value.asBoolean() }
        if (!SourceLifecycleBusinessService.declaresSupportedCapabilities(flags, minimumSdk)) invalidManifest()
        return SourceDescriptor(
            id,
            manifest.text("name"),
            manifest.text("language"),
            version,
            flags,
            upstreamSourceId = upstreamSourceId,
            upstreamIdentity = identity?.asText(),
            acceptedUpstreamSourceIds = accepted,
            minimumSdk = minimumSdk,
        )
    }

    private fun packageUrl(value: JsonElement?): String {
        if (!value.isText || value.asText().length !in 1..8192) invalidPackage()
        val raw = value.asText()
        if (!HTTP_URL.containsMatchIn(raw.trim())) invalidPackage()
        val url = DistributionUrl.parse(raw) ?: invalidPackage()
        if (url.hasCredentials || url.hasFragment) invalidPackage()
        return url.toString()
    }

    private fun JsonObject.text(name: String): String =
        get(name).let {
            if (!it.isText || it.asText().let { value -> value.isBlank() || value.length > 8192 }) invalidManifest()
            it.asText()
        }

    private fun contract(value: JsonElement?): Long = safePositiveInteger(value) ?: incompatible()

    private fun safePositiveInteger(value: JsonElement?): Long? {
        if (!value.isNumber) return null
        val number = value.asDouble()
        return number.toLong().takeIf { it in 1..MAX_SAFE_INTEGER && number == it.toDouble() }
    }

    private fun incompatible(): Nothing = throw DistributionFailure("INCOMPATIBLE_SOURCE_CONTRACT", "Unsupported source contract")

    private fun invalidIndex(message: String): Nothing = throw DistributionFailure("INVALID_SOURCE_INDEX", message)

    private fun invalidManifest(): Nothing = throw DistributionFailure("INVALID_SOURCE_MANIFEST", "Invalid declarative source manifest")

    private fun invalidPackage(): Nothing = throw DistributionFailure("INVALID_SOURCE_PACKAGE", "Invalid declarative source package")

    internal companion object {
        fun isPackagePath(path: String): Boolean =
            path.length in 1..512 &&
                path.split('/').all { ENTRY_SEGMENT.matches(it) && !it.endsWith('.') && !DEVICE_NAME.matches(it) }

        const val SUPPORTED_VERSION = 1L
        val SUPPORTED_PACKAGE_VERSIONS = setOf(1L)
        const val MAX_SAFE_INTEGER = 9_007_199_254_740_991L
        val SOURCE_ID = Regex("[A-Za-z0-9][A-Za-z0-9._-]{0,199}")
        val ENTRY_SEGMENT = Regex("[A-Za-z0-9_@.-]+")
        val DEVICE_NAME = Regex("(?:con|prn|aux|nul|com[1-9]|lpt[1-9])(?:\\..*)?", RegexOption.IGNORE_CASE)
        val HTTP_URL = Regex("^https?:", RegexOption.IGNORE_CASE)
        val HASH = Regex("[0-9a-f]{64}")
        val CAPABILITIES =
            listOf("popular", "latestUpdates", "filters", "dynamicFilters", "preferences", "browserVerification", "imageUrlResolution")
    }
}
