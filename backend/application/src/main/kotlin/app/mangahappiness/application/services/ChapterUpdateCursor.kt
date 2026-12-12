package app.mangahappiness.application.services

import app.mangahappiness.application.models.ChapterUpdatePosition
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

internal class ChapterUpdateCursor {
    private val key = SecretKeySpec(ByteArray(32).also(SecureRandom()::nextBytes), ALGORITHM)

    fun encode(
        owner: String,
        position: ChapterUpdatePosition,
    ): String {
        val payload =
            ByteBuffer
                .allocate(PAYLOAD_SIZE)
                .put(VERSION)
                .putLong(position.discoveredAt)
                .putInt(position.itemId)
                .array()
        return encoder.encodeToString(payload + signature(owner, payload))
    }

    fun decode(
        owner: String,
        token: String,
    ): ChapterUpdatePosition? {
        if (token.length != TOKEN_LENGTH) return null
        val bytes = runCatching { Base64.getUrlDecoder().decode(token) }.getOrNull() ?: return null
        if (bytes.size != PAYLOAD_SIZE + SIGNATURE_SIZE || encoder.encodeToString(bytes) != token) return null
        val payload = bytes.copyOfRange(0, PAYLOAD_SIZE)
        val signature = bytes.copyOfRange(PAYLOAD_SIZE, bytes.size)
        if (!MessageDigest.isEqual(signature, signature(owner, payload))) return null
        val fields = ByteBuffer.wrap(payload)
        if (fields.get() != VERSION) return null
        val discoveredAt = fields.long
        val itemId = fields.int
        if (itemId <= 0) return null
        return ChapterUpdatePosition(discoveredAt, itemId)
    }

    private fun signature(
        owner: String,
        payload: ByteArray,
    ): ByteArray =
        Mac.getInstance(ALGORITHM).run {
            init(key)
            update(payload)
            doFinal(owner.encodeToByteArray())
        }

    private companion object {
        const val VERSION: Byte = 1
        const val ALGORITHM = "HmacSHA256"
        const val PAYLOAD_SIZE = 1 + Long.SIZE_BYTES + Int.SIZE_BYTES
        const val SIGNATURE_SIZE = 32
        const val TOKEN_LENGTH = ((PAYLOAD_SIZE + SIGNATURE_SIZE) * 8 + 5) / 6
        val encoder: Base64.Encoder = Base64.getUrlEncoder().withoutPadding()
    }
}
