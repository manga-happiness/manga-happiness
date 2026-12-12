package app.mangahappiness.infrastructure.json

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.longOrNull

/**
 * JSON trees shared by the infrastructure adapters, with kotlinx.serialization. Domain types are
 * encoded explicitly by their adapters; this object converts plain values (maps, lists, strings,
 * numbers, booleans, enums and null) and reads them back.
 */
object JsonValues {
    /** Parsing and printing of JSON trees; unknown keys are the caller's to ignore. */
    val json: Json = Json { ignoreUnknownKeys = true }

    fun parse(text: String): JsonElement = json.parseToJsonElement(text)

    fun print(element: JsonElement): String = json.encodeToString(JsonElement.serializer(), element)

    /** Encodes a plain value; map keys become strings and keep their iteration order. */
    fun element(value: Any?): JsonElement =
        when (value) {
            null -> JsonNull
            is JsonElement -> value
            is String -> JsonPrimitive(value)
            is Boolean -> JsonPrimitive(value)
            is Number -> JsonPrimitive(value)
            is Enum<*> -> JsonPrimitive(value.name)
            is Map<*, *> -> JsonObject(value.entries.associate { (key, item) -> key.toString() to element(item) })
            is Iterable<*> -> JsonArray(value.map(::element))
            is Array<*> -> JsonArray(value.map(::element))
            else -> throw IllegalArgumentException("Not a plain JSON value: ${value::class.java.name}")
        }

    fun encode(value: Any?): String = print(element(value))

    /** Decodes a tree back to plain values: objects as maps, arrays as lists, integers as Long. */
    fun plain(element: JsonElement): Any? =
        when (element) {
            JsonNull -> {
                null
            }

            is JsonObject -> {
                element.mapValues { (_, item) -> plain(item) }
            }

            is JsonArray -> {
                element.map(::plain)
            }

            is JsonPrimitive -> {
                when {
                    element.isString -> element.content
                    element.booleanOrNull != null -> element.booleanOrNull
                    element.longOrNull != null -> element.longOrNull
                    else -> element.doubleOrNull
                }
            }
        }

    /** The string at [key], or null when it is missing, null or not a string. */
    fun JsonObject.text(key: String): String? = (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull

    fun JsonObject.obj(key: String): JsonObject? = this[key] as? JsonObject

    fun JsonObject.array(key: String): JsonArray? = this[key] as? JsonArray
}
