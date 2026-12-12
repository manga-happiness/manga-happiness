package app.mangahappiness.infrastructure.storage.exposed.adapters

import java.math.BigInteger
import java.security.SecureRandom

private const val CROCKFORD_BASE32 = "0123456789ABCDEFGHJKMNPQRSTVWXYZ"
private val libraryIdRandom = SecureRandom()

internal fun libraryUlid(timestamp: Long): String {
    require(timestamp in 0 until (1L shl 48))
    val bytes = ByteArray(16).also(libraryIdRandom::nextBytes)
    for (index in 0..5) {
        bytes[index] = (timestamp ushr (40 - 8 * index)).toByte()
    }

    var value = BigInteger(1, bytes)
    val encoded = CharArray(26)
    for (index in encoded.indices.reversed()) {
        encoded[index] = CROCKFORD_BASE32[value.toInt() and 31]
        value = value.shiftRight(5)
    }
    return encoded.concatToString()
}
