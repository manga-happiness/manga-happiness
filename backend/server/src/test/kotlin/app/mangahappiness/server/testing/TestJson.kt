package app.mangahappiness.server.testing

import app.mangahappiness.server.http.JSON
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.longOrNull

/** Reading and writing JSON in API tests, with kotlinx.serialization. */
internal object TestJson {
    private val json = Json { prettyPrint = false }
    private val pretty = Json { prettyPrint = true }

    fun readTree(text: String): JsonNode = JsonNode(json.parseToJsonElement(text))

    fun readTree(bytes: ByteArray): JsonNode = readTree(bytes.decodeToString())

    fun write(element: JsonElement): String = json.encodeToString(JsonElement.serializer(), element)

    fun writePretty(element: JsonElement): String = pretty.encodeToString(JsonElement.serializer(), element)
}

/**
 * A read-only view of a JSON value for assertions. Navigation never fails: a missing member is a
 * missing node, and conversions of missing or mistyped values give empty defaults.
 */
internal class JsonNode(
    val element: JsonElement?,
) : Iterable<JsonNode> {
    val isMissingNode: Boolean get() = element == null
    val isNull: Boolean get() = element == JsonNull
    val isArray: Boolean get() = element is JsonArray
    val isObject: Boolean get() = element is JsonObject
    val isTextual: Boolean get() = (element as? JsonPrimitive)?.isString == true
    val isNumber: Boolean get() =
        (element as? JsonPrimitive)?.let { !it.isString && (it.longOrNull != null || it.doubleOrNull != null) } ==
            true

    fun path(name: String): JsonNode = JsonNode((element as? JsonObject)?.get(name))

    fun path(index: Int): JsonNode = JsonNode((element as? JsonArray)?.getOrNull(index))

    /** The member [name], or null when it is absent (a JSON null is a node). */
    fun get(name: String): JsonNode? = (element as? JsonObject)?.get(name)?.let(::JsonNode)

    fun get(index: Int): JsonNode? = (element as? JsonArray)?.getOrNull(index)?.let(::JsonNode)

    fun has(name: String): Boolean = (element as? JsonObject)?.containsKey(name) == true

    fun at(pointer: String): JsonNode =
        pointer
            .removePrefix("/")
            .split('/')
            .filter(String::isNotEmpty)
            .fold(this) { node, part -> if (node.isArray) node.path(part.toIntOrNull() ?: -1) else node.path(part) }

    /** Text of a scalar (numbers and booleans as written), `"null"` for null, empty otherwise. */
    fun asString(): String =
        when (element) {
            JsonNull -> "null"
            is JsonPrimitive -> element.content
            else -> ""
        }

    fun asText(): String = asString()

    /** The string of a textual value, or null. */
    fun textValue(): String? = (element as? JsonPrimitive)?.takeIf { it.isString }?.content

    fun asLong(): Long = (element as? JsonPrimitive)?.let { it.longOrNull ?: it.doubleOrNull?.toLong() ?: it.content.toLongOrNull() } ?: 0

    fun asInt(): Int = asLong().toInt()

    fun asDouble(): Double = (element as? JsonPrimitive)?.let { it.doubleOrNull ?: it.content.toDoubleOrNull() } ?: 0.0

    fun asBoolean(): Boolean = (element as? JsonPrimitive)?.let { it.booleanOrNull ?: (it.content == "true") } ?: false

    fun size(): Int =
        when (element) {
            is JsonObject -> element.size
            is JsonArray -> element.size
            else -> 0
        }

    fun isEmpty(): Boolean = size() == 0

    /** The members of an object, in order. */
    fun properties(): Set<Map.Entry<String, JsonNode>> =
        (element as? JsonObject)?.entries?.associateTo(LinkedHashMap()) { it.key to JsonNode(it.value) }?.entries ?: emptySet()

    fun propertyNames(): List<String> = (element as? JsonObject)?.keys?.toList().orEmpty()

    fun values(): List<JsonNode> = toList()

    /** Elements of an array, or member values of an object. */
    override fun iterator(): Iterator<JsonNode> =
        when (element) {
            is JsonArray -> element.map(::JsonNode).iterator()
            is JsonObject -> element.values.map(::JsonNode).iterator()
            else -> emptyList<JsonNode>().iterator()
        }

    override fun equals(other: Any?): Boolean = other is JsonNode && other.element == element

    override fun hashCode(): Int = element.hashCode()

    /** The JSON text of the value; empty for a missing node. */
    override fun toString(): String = element?.let(TestJson::write).orEmpty()
}
