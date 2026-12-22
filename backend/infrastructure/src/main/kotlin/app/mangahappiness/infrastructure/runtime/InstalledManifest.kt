package app.mangahappiness.infrastructure.runtime

import app.mangahappiness.application.SourceFailure
import app.mangahappiness.domain.models.source.SourceDescriptor
import app.mangahappiness.domain.services.SourceLifecycleBusinessService
import app.mangahappiness.domain.services.UpstreamSourceIdBusinessService
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull

/**
 * The descriptor of a verified package's manifest, read statically as the SDK reads it. Accepted
 * upstream source IDs follow the SDK rule and fail with `INVALID_SOURCE_MANIFEST`.
 */
internal object InstalledManifest {
    fun descriptor(manifest: JsonElement?): SourceDescriptor {
        val capabilities = manifest.path("capabilities") as? JsonObject
        val flags = capabilities?.filterKeys { it != "upstreamIdentity" }
        if (flags == null || flags.values.any { bool(it) == null }) throw SourceFailure("INVALID_PAYLOAD")
        val identity = capabilities["upstreamIdentity"]?.let { (it as? JsonPrimitive)?.takeIf { value -> value.isString }?.content }
        if (capabilities["upstreamIdentity"] != null && identity !in SourceDescriptor.UPSTREAM_IDENTITY_MODES) {
            throw SourceFailure("INVALID_PAYLOAD")
        }
        val minimumSdk = manifest.path("minimumSdk")?.let { text(manifest, "minimumSdk") }
        val booleans = flags.mapValues { checkNotNull(bool(it.value)) }
        if (!SourceLifecycleBusinessService.declaresSupportedCapabilities(booleans, minimumSdk)) invalid()
        val upstream =
            ((manifest.path("upstream") as? JsonObject)?.get("sourceId") as? JsonPrimitive)
                ?.takeIf { it.isString && it.content.isNotBlank() }
                ?.content
        return SourceDescriptor(
            text(manifest, "id"),
            text(manifest, "name"),
            text(manifest, "language"),
            text(manifest, "version"),
            booleans,
            upstreamSourceId = upstream,
            upstreamIdentity = identity,
            acceptedUpstreamSourceIds = accepted(manifest.path(ACCEPTED), manifest is JsonObject && ACCEPTED in manifest, upstream),
            minimumSdk = minimumSdk,
        )
    }

    private fun accepted(
        value: JsonElement?,
        declared: Boolean,
        primary: String?,
    ): List<String> {
        if (!declared) return emptyList()
        val ids =
            (value as? JsonArray)?.map { (it as? JsonPrimitive)?.takeIf { id -> id.isString }?.content ?: invalid() } ?: invalid()
        if (!UpstreamSourceIdBusinessService.validAccepted(ids, primary)) invalid()
        return ids
    }

    private fun invalid(): Nothing = throw SourceFailure("INVALID_SOURCE_MANIFEST")

    private fun JsonElement?.path(key: String): JsonElement? = (this as? JsonObject)?.get(key)

    private fun bool(value: JsonElement?): Boolean? = (value as? JsonPrimitive)?.takeUnless { it.isString }?.booleanOrNull

    private fun text(
        value: JsonElement?,
        field: String,
    ): String {
        val text = value.path(field) as? JsonPrimitive
        if (text == null || !text.isString || text.content.isBlank()) throw SourceFailure("INVALID_PAYLOAD")
        return text.content
    }

    private const val ACCEPTED = "acceptedUpstreamSourceIds"
}
