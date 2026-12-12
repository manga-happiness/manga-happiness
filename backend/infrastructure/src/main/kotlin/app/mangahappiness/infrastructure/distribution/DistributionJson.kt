package app.mangahappiness.infrastructure.distribution

import app.mangahappiness.infrastructure.json.JsonValues
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.JsonUnquotedLiteral
import java.math.BigInteger

/**
 * Strict JSON for published distribution documents (indexes, manifests and package metadata).
 *
 * The documents keep the acceptance they always had: RFC 8259 syntax only (no comments, trailing
 * commas, unquoted or non-finite literals, leading zeros or raw control characters in strings),
 * a single top-level value, at most 500 levels of nesting, numbers of at most 1000 characters and
 * names of at most 50000. Duplicate names keep the last value at the first position. Numbers are
 * held as their value (an integer, or the nearest double for fractions and exponents), so they
 * print canonically ("1e2" as 100.0) and non-finite doubles print as strings. Documents this
 * package wrote are read back with [parse] too, so large integers keep every digit.
 */
@OptIn(ExperimentalSerializationApi::class)
internal object DistributionJson {
    private const val MAX_DEPTH = 500
    private const val MAX_NUMBER_LENGTH = 1000
    private const val MAX_NAME_LENGTH = 50_000

    /** Parses one strict JSON document; failures are [SerializationException]. */
    fun parse(text: String): JsonElement = Reader(text).document()

    /** Compact JSON text of [element], with non-finite numbers written as strings. */
    fun print(element: JsonElement): String = upperCaseEscapes(JsonValues.print(printable(element)))

    /** Writes the hex digits of unicode escapes in upper case, as the documents have always been written. */
    private fun upperCaseEscapes(text: String): String {
        if ("\\u" !in text) return text
        val result = StringBuilder(text.length)
        var i = 0
        while (i < text.length) {
            val c = text[i]
            result.append(c)
            if (c == '\\' && i + 1 < text.length) {
                val next = text[i + 1]
                result.append(next)
                i += 2
                if (next == 'u') {
                    repeat(4) { result.append(text[i++].uppercaseChar()) }
                }
            } else {
                i++
            }
        }
        return result.toString()
    }

    private fun printable(element: JsonElement): JsonElement =
        when (element) {
            is JsonObject -> JsonObject(element.mapValues { (_, value) -> printable(value) })
            is JsonArray -> JsonArray(element.map(::printable))
            JsonNull -> element
            is JsonPrimitive -> if (!element.isString && element.content in NON_FINITE) JsonPrimitive(element.content) else element
        }

    private val NON_FINITE = setOf("Infinity", "-Infinity", "NaN")

    private class Reader(
        private val text: String,
    ) {
        private var pos = 0

        fun document(): JsonElement {
            skipWhitespace()
            val value = value(0)
            skipWhitespace()
            if (pos != text.length) fail("Trailing content")
            return value
        }

        private fun value(depth: Int): JsonElement {
            if (pos >= text.length) fail("Unexpected end of document")
            return when (val c = text[pos]) {
                '{' -> obj(depth + 1)
                '[' -> array(depth + 1)
                '"' -> JsonPrimitive(string(Int.MAX_VALUE))
                't' -> literal("true", JsonPrimitive(true))
                'f' -> literal("false", JsonPrimitive(false))
                'n' -> literal("null", JsonNull)
                else -> if (c == '-' || c in '0'..'9') number() else fail("Unexpected character")
            }
        }

        private fun obj(depth: Int): JsonObject {
            if (depth > MAX_DEPTH) fail("Document nesting is too deep")
            pos++
            val members = LinkedHashMap<String, JsonElement>()
            skipWhitespace()
            if (peek() == '}') {
                pos++
                return JsonObject(members)
            }
            while (true) {
                skipWhitespace()
                if (peek() != '"') fail("Expected a member name")
                val name = string(MAX_NAME_LENGTH)
                skipWhitespace()
                if (peek() != ':') fail("Expected ':'")
                pos++
                skipWhitespace()
                members[name] = value(depth)
                skipWhitespace()
                when (peek()) {
                    ',' -> {
                        pos++
                    }

                    '}' -> {
                        pos++
                        return JsonObject(members)
                    }

                    else -> {
                        fail("Expected ',' or '}'")
                    }
                }
            }
        }

        private fun array(depth: Int): JsonArray {
            if (depth > MAX_DEPTH) fail("Document nesting is too deep")
            pos++
            val items = mutableListOf<JsonElement>()
            skipWhitespace()
            if (peek() == ']') {
                pos++
                return JsonArray(items)
            }
            while (true) {
                skipWhitespace()
                items += value(depth)
                skipWhitespace()
                when (peek()) {
                    ',' -> {
                        pos++
                    }

                    ']' -> {
                        pos++
                        return JsonArray(items)
                    }

                    else -> {
                        fail("Expected ',' or ']'")
                    }
                }
            }
        }

        private fun string(maxLength: Int): String {
            pos++
            val result = StringBuilder()
            while (true) {
                if (pos >= text.length) fail("Unterminated string")
                val c = text[pos++]
                when {
                    c == '"' -> {
                        break
                    }

                    c < ' ' -> {
                        fail("Unescaped control character in string")
                    }

                    c == '\\' -> {
                        if (pos >= text.length) fail("Unterminated string")
                        when (text[pos++]) {
                            '"' -> result.append('"')
                            '\\' -> result.append('\\')
                            '/' -> result.append('/')
                            'b' -> result.append('\b')
                            'f' -> result.append('\u000c')
                            'n' -> result.append('\n')
                            'r' -> result.append('\r')
                            't' -> result.append('\t')
                            'u' -> result.append(unicodeEscape())
                            else -> fail("Invalid escape")
                        }
                    }

                    else -> {
                        result.append(c)
                    }
                }
            }
            if (result.length > maxLength) fail("Name is too long")
            return result.toString()
        }

        private fun unicodeEscape(): Char {
            if (pos + 4 > text.length) fail("Invalid escape")
            var value = 0
            repeat(4) {
                val digit = text[pos++].let { if (it < '\u0080') Character.digit(it, 16) else -1 }
                if (digit == -1) fail("Invalid escape")
                value = value * 16 + digit
            }
            return value.toChar()
        }

        private fun literal(
            word: String,
            value: JsonElement,
        ): JsonElement {
            if (!text.startsWith(word, pos)) fail("Unexpected literal")
            pos += word.length
            if (pos < text.length && (text[pos].isLetterOrDigit() || text[pos] == '_')) fail("Unexpected literal")
            return value
        }

        private fun number(): JsonElement {
            val start = pos
            if (peek() == '-') pos++
            val integerStart = pos
            when {
                peek() == '0' -> pos++
                peek() in '1'..'9' -> while (peek() in '0'..'9') pos++
                else -> fail("Invalid number")
            }
            val integerDigits = pos - integerStart
            var fraction = false
            if (peek() == '.') {
                fraction = true
                pos++
                if (peek() !in '0'..'9') fail("Invalid number")
                while (peek() in '0'..'9') pos++
            }
            if (peek() == 'e' || peek() == 'E') {
                fraction = true
                pos++
                if (peek() == '+' || peek() == '-') pos++
                if (peek() !in '0'..'9') fail("Invalid number")
                while (peek() in '0'..'9') pos++
            }
            if (peek() in '0'..'9' || peek() == '.' || peek()?.isLetter() == true) fail("Invalid number")
            val token = text.substring(start, pos)
            if (!fraction) {
                if (integerDigits > MAX_NUMBER_LENGTH) fail("Number is too long")
                val value = BigInteger(token)
                // Integers beyond Long keep their digits; a plain literal would print as the nearest double.
                return if (value.bitLength() < 64) JsonPrimitive(value.toLong()) else JsonUnquotedLiteral(value.toString())
            }
            if (token.length > MAX_NUMBER_LENGTH) fail("Number is too long")
            return JsonPrimitive(token.toDouble())
        }

        private fun peek(): Char? = text.getOrNull(pos)

        private fun skipWhitespace() {
            while (pos < text.length && text[pos].let { it == ' ' || it == '\t' || it == '\n' || it == '\r' }) pos++
        }

        private fun fail(message: String): Nothing = throw SerializationException("Invalid JSON: $message")
    }
}

/** The member [name] of an object, or null when absent or when this is not an object (a missing node). */
internal fun JsonElement?.field(name: String): JsonElement? = (this as? JsonObject)?.get(name)

internal val JsonElement?.isText: Boolean get() = this is JsonPrimitive && isString

internal val JsonElement?.isBooleanValue: Boolean
    get() = this is JsonPrimitive && !isString && this !is JsonNull && (content == "true" || content == "false")

internal val JsonElement?.isNumber: Boolean
    get() = this is JsonPrimitive && !isString && this !is JsonNull && content != "true" && content != "false"

/** Scalar text: a string's value, a number's or boolean's literal; empty for null, containers or a missing node. */
internal fun JsonElement?.asText(): String = (this as? JsonPrimitive)?.takeUnless { it is JsonNull }?.content ?: ""

internal fun JsonElement?.asDouble(): Double = if (isNumber) (this as JsonPrimitive).content.toDouble() else 0.0

internal fun JsonElement?.asBoolean(): Boolean = isBooleanValue && (this as JsonPrimitive).content == "true"

/** A number's (truncated) value or a numeric string's value; 0 otherwise. */
internal fun JsonElement?.asLong(): Long =
    when {
        isNumber -> (this as JsonPrimitive).content.let { it.toLongOrNull() ?: it.toDouble().toLong() }
        isText -> (this as JsonPrimitive).content.trim().toLongOrNull() ?: 0
        else -> 0
    }
