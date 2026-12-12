package app.mangahappiness.infrastructure.trackers

import app.mangahappiness.infrastructure.json.JsonValues
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.longOrNull

/*
 * Lenient reading of tracker answers: a missing key, a null or a value of another kind yields the
 * given default, so a changed upstream field never breaks the whole answer.
 */

/** The object, or null for any other value. */
internal fun parseObject(bytes: ByteArray): JsonObject? =
    runCatching { JsonValues.parse(bytes.toString(Charsets.UTF_8)) }.getOrNull() as? JsonObject

/** The value at [key] when this is an object. */
internal fun JsonElement?.at(key: String): JsonElement? = (this as? JsonObject)?.get(key)

internal fun JsonElement?.asObject(): JsonObject? = this as? JsonObject

/** The array items, or an object's values, or nothing. */
internal fun JsonElement?.items(): List<JsonElement> =
    when (this) {
        is JsonArray -> this
        is JsonObject -> values.toList()
        else -> emptyList()
    }

internal fun JsonElement?.isText(): Boolean = (this as? JsonPrimitive)?.isString == true

internal fun JsonElement?.isNumber(): Boolean {
    val primitive = this as? JsonPrimitive ?: return false
    return !primitive.isString && primitive.booleanOrNull == null && primitive.doubleOrNull != null
}

/** The text of a scalar (a number's literal included), or [default]. */
internal fun JsonElement?.text(default: String): String {
    val primitive = this as? JsonPrimitive ?: return default
    if (!primitive.isString && primitive.content == "null") return default
    return primitive.content
}

internal fun JsonElement?.long(default: Long): Long {
    val primitive = this as? JsonPrimitive ?: return default
    if (primitive.isString) return primitive.content.trim().let { it.toLongOrNull() ?: it.toDoubleOrNull()?.toLong() } ?: default
    primitive.booleanOrNull?.let { return if (it) 1 else 0 }
    return primitive.longOrNull ?: primitive.doubleOrNull?.toLong() ?: default
}

internal fun JsonElement?.int(default: Int): Int {
    val primitive = this as? JsonPrimitive ?: return default
    if (primitive.isString) return primitive.content.trim().let { it.toIntOrNull() ?: it.toDoubleOrNull()?.toInt() } ?: default
    primitive.booleanOrNull?.let { return if (it) 1 else 0 }
    return primitive.longOrNull?.toInt() ?: primitive.doubleOrNull?.toInt() ?: default
}

internal fun JsonElement?.double(default: Double): Double {
    val primitive = this as? JsonPrimitive ?: return default
    if (primitive.isString) return primitive.content.trim().toDoubleOrNull() ?: default
    primitive.booleanOrNull?.let { return if (it) 1.0 else 0.0 }
    return primitive.doubleOrNull ?: default
}

internal fun JsonElement?.bool(default: Boolean): Boolean {
    val primitive = this as? JsonPrimitive ?: return default
    if (primitive.isString) return primitive.content.trim().toBooleanStrictOrNull() ?: default
    primitive.booleanOrNull?.let { return it }
    return primitive.longOrNull?.let { it != 0L } ?: primitive.doubleOrNull?.let { it != 0.0 } ?: default
}
