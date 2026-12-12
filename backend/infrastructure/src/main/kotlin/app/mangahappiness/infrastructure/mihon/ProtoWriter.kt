package app.mangahappiness.infrastructure.mihon

import java.io.ByteArrayOutputStream

/** Minimal protobuf wire-format writer matching the field encodings of the kotlinx-serialization backup. */
internal class ProtoWriter {
    private val output = ByteArrayOutputStream()

    fun bytes(): ByteArray = output.toByteArray()

    private fun rawVarint(value: Long) {
        var remaining = value

        while (remaining and 0x7fL.inv() != 0L) {
            output.write(((remaining and 0x7f) or 0x80).toInt())
            remaining = remaining ushr 7
        }
        output.write(remaining.toInt())
    }

    private fun tag(
        number: Int,
        wire: Int,
    ) = rawVarint(((number shl 3) or wire).toLong())

    fun long(
        number: Int,
        value: Long,
    ) {
        tag(number, ProtoReader.WIRE_VARINT)
        rawVarint(value)
    }

    fun int(
        number: Int,
        value: Int,
    ) = long(number, value.toLong())

    fun bool(
        number: Int,
        value: Boolean,
    ) = long(number, if (value) 1 else 0)

    fun float(
        number: Int,
        value: Float,
    ) {
        tag(number, ProtoReader.WIRE_FIXED32)
        val bits = value.toRawBits()

        for (index in 0 until 4) output.write((bits ushr (8 * index)) and 0xff)
    }

    fun bytes(
        number: Int,
        value: ByteArray,
    ) {
        tag(number, ProtoReader.WIRE_LENGTH)
        rawVarint(value.size.toLong())
        output.write(value)
    }

    fun string(
        number: Int,
        value: String,
    ) = bytes(number, value.toByteArray(Charsets.UTF_8))

    fun message(
        number: Int,
        build: ProtoWriter.() -> Unit,
    ) = bytes(number, ProtoWriter().apply(build).bytes())
}
