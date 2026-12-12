package app.mangahappiness.infrastructure.mihon

import app.mangahappiness.application.MihonFailure

/**
 * Minimal protobuf wire-format reader over a bounded slice: varint, 64-bit, length-delimited and
 * 32-bit fields. Every malformed or truncated field fails with `MIHON_INVALID_FILE`.
 */
internal class ProtoReader(
    private val bytes: ByteArray,
    private var position: Int = 0,
    private val end: Int = bytes.size,
) {
    fun hasMore(): Boolean = position < end

    /** The next field as (number, wire type). */
    fun tag(): Pair<Int, Int> {
        val key = varint()
        val number = (key ushr 3).toInt()
        val wire = (key and 7).toInt()

        if (number <= 0 || key ushr 3 > Int.MAX_VALUE) invalid()

        return number to wire
    }

    fun varint(): Long {
        var result = 0L
        var shift = 0

        while (shift < 64) {
            if (position >= end) invalid()
            val byte = bytes[position++].toInt()

            result = result or ((byte and 0x7f).toLong() shl shift)
            if (byte and 0x80 == 0) return result
            shift += 7
        }

        invalid()
    }

    fun fixed32(): Int {
        if (end - position < 4) invalid()
        var value = 0

        for (index in 0 until 4) value = value or ((bytes[position + index].toInt() and 0xff) shl (8 * index))
        position += 4

        return value
    }

    fun fixed64(): Long {
        if (end - position < 8) invalid()
        var value = 0L

        for (index in 0 until 8) value = value or ((bytes[position + index].toLong() and 0xff) shl (8 * index))
        position += 8

        return value
    }

    /** A nested reader over the next length-delimited field. */
    fun message(): ProtoReader {
        val length = varint()

        if (length < 0 || length > end - position) invalid()
        val start = position

        position += length.toInt()

        return ProtoReader(bytes, start, position)
    }

    fun string(): String {
        val slice = message()

        return String(bytes, slice.position, slice.end - slice.position, Charsets.UTF_8)
    }

    fun skip(wire: Int) {
        when (wire) {
            WIRE_VARINT -> varint()
            WIRE_FIXED64 -> fixed64()
            WIRE_LENGTH -> message()
            WIRE_FIXED32 -> fixed32()
            else -> invalid()
        }
    }

    companion object {
        const val WIRE_VARINT = 0
        const val WIRE_FIXED64 = 1
        const val WIRE_LENGTH = 2
        const val WIRE_FIXED32 = 5

        fun invalid(): Nothing = throw MihonFailure(MihonFailure.INVALID_FILE)
    }
}
