package app.mangahappiness.infrastructure.storage

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.longOrNull

/*
 * Lenient reading of stored JSON trees: a missing key, a null or a value of another kind reads as
 * empty, zero or false, so callers decide what a malformed document means.
 */

/** The value at [key] when this is an object. */
internal fun JsonElement?.field(key: String): JsonElement? = (this as? JsonObject)?.get(key)

/** The array items, or an object's values, or nothing. */
internal fun JsonElement?.elements(): List<JsonElement> =
    when (this) {
        is JsonArray -> this
        is JsonObject -> values.toList()
        else -> emptyList()
    }

/** The text of a scalar (a number's literal included); empty for null, missing or a container. */
internal fun scalar(node: JsonElement?): String = (node as? JsonPrimitive)?.takeUnless { it is JsonNull }?.content ?: ""

/** Whether this is a JSON string. */
internal fun JsonElement?.isText(): Boolean = this is JsonPrimitive && this !is JsonNull && isString

/** Whether this is a JSON boolean. */
internal fun JsonElement?.isFlag(): Boolean = this is JsonPrimitive && this !is JsonNull && !isString && booleanOrNull != null

/** Whether this is a JSON number without fraction or exponent. */
internal fun JsonElement?.isIntegral(): Boolean = this is JsonPrimitive && this !is JsonNull && !isString && longOrNull != null

/** A number (truncated), a numeric text or a boolean as 1 or 0; 0 otherwise. */
internal fun JsonElement?.longValue(): Long {
    val primitive = this as? JsonPrimitive ?: return 0
    if (primitive is JsonNull) return 0
    if (primitive.isString) return primitive.content.trim().let { it.toLongOrNull() ?: it.toDoubleOrNull()?.toLong() } ?: 0
    primitive.booleanOrNull?.let { return if (it) 1 else 0 }
    return primitive.longOrNull ?: primitive.doubleOrNull?.toLong() ?: 0
}

internal fun JsonElement?.intValue(): Int = longValue().toInt()

/** A boolean, a `true`/`false` text or a non-zero number; false otherwise. */
internal fun JsonElement?.flagValue(): Boolean {
    val primitive = this as? JsonPrimitive ?: return false
    if (primitive is JsonNull) return false
    if (primitive.isString) return primitive.content.trim() == "true"
    primitive.booleanOrNull?.let { return it }
    return (primitive.doubleOrNull ?: 0.0) != 0.0
}
