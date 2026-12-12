package app.mangahappiness.infrastructure.security

import java.security.GeneralSecurityException
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Encrypts reversible secrets stored in business SQLite with AES-256-GCM. Every value has its own
 * random nonce and is bound to [context] (the row it belongs to) as additional authenticated data,
 * so a value copied to another row does not decrypt. The text form is `v1:<base64url>` of
 * nonce, ciphertext and tag. Neither the key nor plaintext ever appear in messages.
 */
class SecretCipher(
    key: ByteArray,
    private val random: SecureRandom = SecureRandom(),
) {
    private val spec = SecretKeySpec(key.copyOf(), "AES")

    init {
        require(key.size == KEY_BYTES)
    }

    fun encrypt(
        plaintext: String,
        context: String,
    ): String {
        val nonce = ByteArray(NONCE_BYTES).also(random::nextBytes)
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, spec, GCMParameterSpec(TAG_BITS, nonce))
        cipher.updateAAD(context.toByteArray(Charsets.UTF_8))
        val sealed = cipher.doFinal(plaintext.toByteArray(Charsets.UTF_8))
        return PREFIX + Base64.getUrlEncoder().withoutPadding().encodeToString(nonce + sealed)
    }

    /** The plaintext of [value]; [SecretDecryptionException] when it was not sealed by this key for [context]. */
    fun decrypt(
        value: String,
        context: String,
    ): String {
        if (!value.startsWith(PREFIX)) throw SecretDecryptionException()
        val bytes =
            try {
                Base64.getUrlDecoder().decode(value.removePrefix(PREFIX))
            } catch (_: IllegalArgumentException) {
                throw SecretDecryptionException()
            }
        if (bytes.size < NONCE_BYTES + TAG_BITS / 8) throw SecretDecryptionException()
        return try {
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, spec, GCMParameterSpec(TAG_BITS, bytes, 0, NONCE_BYTES))
            cipher.updateAAD(context.toByteArray(Charsets.UTF_8))
            String(cipher.doFinal(bytes, NONCE_BYTES, bytes.size - NONCE_BYTES), Charsets.UTF_8)
        } catch (_: GeneralSecurityException) {
            throw SecretDecryptionException()
        }
    }

    override fun toString(): String = "SecretCipher"

    companion object {
        const val VARIABLE = "MANGA_SECRETS_KEY"
        private const val PREFIX = "v1:"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val KEY_BYTES = 32
        private const val NONCE_BYTES = 12
        private const val TAG_BITS = 128

        /**
         * The cipher of the configured key: 32 bytes in base64 (standard or URL alphabet). A missing
         * or malformed key stops the application with a message that never repeats the value.
         */
        fun fromConfiguration(value: String): SecretCipher {
            val text = value.trim()
            check(text.isNotEmpty()) {
                "$VARIABLE is required: generate one with `node scripts/server-secret.mjs` and pass it to the application environment"
            }
            val key =
                runCatching { Base64.getDecoder().decode(text) }.getOrNull()
                    ?: runCatching { Base64.getUrlDecoder().decode(text) }.getOrNull()
            check(key != null && key.size == KEY_BYTES) { "$VARIABLE must be 32 random bytes in base64" }
            return SecretCipher(key)
        }
    }
}
