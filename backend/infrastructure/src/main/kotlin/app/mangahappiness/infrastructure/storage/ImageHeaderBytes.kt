package app.mangahappiness.infrastructure.storage

/**
 * The first [size] bytes of an image header, read by offset. Every read past [size] answers null,
 * so a parser never reads beyond the bytes it was given.
 */
internal class ImageHeaderBytes(
    private val bytes: ByteArray,
    val size: Int,
) {
    fun u8(offset: Int): Int? = if (offset in 0 until size) bytes[offset].toInt() and 0xff else null

    fun u16be(offset: Int): Int? = if (fits(offset, 2)) (u(offset) shl 8) or u(offset + 1) else null

    fun u16le(offset: Int): Int? = if (fits(offset, 2)) u(offset) or (u(offset + 1) shl 8) else null

    fun u24le(offset: Int): Int? = if (fits(offset, 3)) u(offset) or (u(offset + 1) shl 8) or (u(offset + 2) shl 16) else null

    fun u32be(offset: Int): Long? =
        if (fits(offset, 4)) {
            (u(offset).toLong() shl 24) or (u(offset + 1).toLong() shl 16) or (u(offset + 2).toLong() shl 8) or u(offset + 3).toLong()
        } else {
            null
        }

    fun u32le(offset: Int): Long? =
        if (fits(offset, 4)) {
            u(offset).toLong() or (u(offset + 1).toLong() shl 8) or (u(offset + 2).toLong() shl 16) or (u(offset + 3).toLong() shl 24)
        } else {
            null
        }

    /** The [length] bytes at [offset] as ASCII, or null when they are not all present. */
    fun ascii(
        offset: Int,
        length: Int,
    ): String? = if (fits(offset, length)) String(bytes, offset, length, Charsets.US_ASCII) else null

    private fun fits(
        offset: Int,
        length: Int,
    ): Boolean = offset >= 0 && length >= 0 && offset <= size - length

    private fun u(offset: Int): Int = bytes[offset].toInt() and 0xff
}
