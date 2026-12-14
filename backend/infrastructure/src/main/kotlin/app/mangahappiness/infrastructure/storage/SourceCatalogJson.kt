package app.mangahappiness.infrastructure.storage

import app.mangahappiness.domain.models.source.AvailableSource
import app.mangahappiness.domain.models.source.SourceDescriptor
import app.mangahappiness.domain.models.source.SourcePackageReference
import app.mangahappiness.infrastructure.json.JsonValues
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** Business snapshot encoding only; no source-specific metadata or contract parsing. */
internal object SourceCatalogJson {
    fun encodeUrls(values: List<String>): String = JsonValues.print(JsonArray(values.map { JsonPrimitive(it) }))

    fun decodeUrls(value: String): List<String> =
        JsonValues.parse(value).elements().map {
            check(it is JsonPrimitive && it.isString)
            it.content
        }

    /** The stored snapshot `{"formatVersion":1,"value":{...}}` with the source's field names. */
    fun encode(value: AvailableSource): String =
        JsonValues.print(
            JsonObject(
                linkedMapOf(
                    "formatVersion" to JsonPrimitive(1),
                    "value" to
                        JsonObject(
                            linkedMapOf(
                                "descriptor" to descriptorFields(value.descriptor),
                                "manifestVersion" to JsonPrimitive(value.manifestVersion),
                                "packageVersion" to JsonPrimitive(value.packageVersion),
                                "hash" to JsonPrimitive(value.hash),
                                "bytes" to JsonPrimitive(value.bytes),
                                "compatible" to JsonPrimitive(value.compatible),
                                "compatibilityError" to JsonPrimitive(value.compatibilityError),
                                "newerThanInstalled" to JsonPrimitive(value.newerThanInstalled),
                                "reference" to JsonObject(mapOf("json" to JsonPrimitive(value.reference.json))),
                                "nsfw" to JsonPrimitive(value.nsfw),
                            ),
                        ),
                ),
            ),
        )

    private fun descriptorFields(value: SourceDescriptor) =
        JsonObject(
            linkedMapOf(
                "id" to JsonPrimitive(value.id),
                "name" to JsonPrimitive(value.name),
                "language" to JsonPrimitive(value.language),
                "version" to JsonPrimitive(value.version),
                "capabilities" to JsonObject(value.capabilities.mapValues { (_, enabled) -> JsonPrimitive(enabled) }),
                "sourceRevision" to JsonPrimitive(value.sourceRevision),
                "upstreamSourceId" to JsonPrimitive(value.upstreamSourceId),
                "upstreamIdentity" to JsonPrimitive(value.upstreamIdentity),
                "acceptedUpstreamSourceIds" to JsonArray(value.acceptedUpstreamSourceIds.map { JsonPrimitive(it) }),
                "minimumSdk" to JsonPrimitive(value.minimumSdk),
            ),
        )

    fun decode(value: String): AvailableSource {
        val document = JsonValues.parse(value)
        check(document.field("formatVersion").longValue() == 1L) { "Unsupported source metadata snapshot" }
        val source = document.field("value")
        val descriptor = source.field("descriptor")
        return AvailableSource(
            SourceDescriptor(
                scalar(descriptor.field("id")),
                scalar(descriptor.field("name")),
                scalar(descriptor.field("language")),
                scalar(descriptor.field("version")),
                (descriptor.field("capabilities") as? JsonObject).orEmpty().mapValues { (_, enabled) -> enabled.flagValue() },
                upstreamSourceId = descriptor.field("upstreamSourceId").takeUnless { it == null || it is JsonNull }?.let(::scalar),
                upstreamIdentity = descriptor.field("upstreamIdentity").takeUnless { it == null || it is JsonNull }?.let(::scalar),
                // A descriptor without the key accepts no other upstream ID.
                acceptedUpstreamSourceIds =
                    descriptor
                        .field("acceptedUpstreamSourceIds")
                        .takeUnless { it == null || it is JsonNull }
                        ?.elements()
                        ?.map(::scalar)
                        ?: emptyList(),
                minimumSdk = descriptor.field("minimumSdk").takeUnless { it == null || it is JsonNull }?.let(::scalar),
            ),
            source.field("manifestVersion").longValue(),
            source.field("packageVersion").longValue(),
            scalar(source.field("hash")),
            source.field("bytes").longValue(),
            source.field("compatible").flagValue(),
            source.field("compatibilityError").takeUnless { it == null || it is JsonNull }?.let(::scalar),
            source.field("newerThanInstalled").flagValue(),
            SourcePackageReference(scalar(source.field("reference").field("json"))),
            source.field("nsfw").flagValue(),
        )
    }
}
