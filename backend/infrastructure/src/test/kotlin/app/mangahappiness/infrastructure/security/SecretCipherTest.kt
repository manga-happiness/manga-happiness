package app.mangahappiness.infrastructure.security

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.util.Base64

class SecretCipherTest {
    private val key = Base64.getEncoder().encodeToString(ByteArray(32) { it.toByte() })
    private val cipher = SecretCipher.fromConfiguration(key)

    @Test
    fun `values round trip, never repeat and are bound to their row`() {
        val first = cipher.encrypt("token-123", "tracker-connection:a:access")
        val second = cipher.encrypt("token-123", "tracker-connection:a:access")
        assertTrue(first.startsWith("v1:"))
        assertNotEquals(first, second, "every value has its own nonce")
        assertFalse(first.contains("token-123"))
        assertEquals("token-123", cipher.decrypt(first, "tracker-connection:a:access"))
        // Copied to another row, or tampered with, it does not open.
        assertThrows<SecretDecryptionException> { cipher.decrypt(first, "tracker-connection:b:access") }
        val tampered = first.dropLast(2) + if (first.endsWith("AA")) "BB" else "AA"
        assertThrows<SecretDecryptionException> { cipher.decrypt(tampered, "tracker-connection:a:access") }
        assertThrows<SecretDecryptionException> { cipher.decrypt("plain", "tracker-connection:a:access") }
    }

    @Test
    fun `another key cannot open the values`() {
        val other = SecretCipher.fromConfiguration(Base64.getUrlEncoder().encodeToString(ByteArray(32) { 7 }))
        assertThrows<SecretDecryptionException> { other.decrypt(cipher.encrypt("x", "c"), "c") }
    }

    @Test
    fun `a missing or malformed key stops startup without repeating it`() {
        val missing = assertThrows<IllegalStateException> { SecretCipher.fromConfiguration("  ") }
        assertTrue(missing.message!!.contains("MANGA_SECRETS_KEY"))
        assertTrue(missing.message!!.contains("server-secret.mjs"))
        val short = assertThrows<IllegalStateException> { SecretCipher.fromConfiguration("c2hvcnQta2V5") }
        assertFalse(short.message!!.contains("c2hvcnQta2V5"))
        assertThrows<IllegalStateException> { SecretCipher.fromConfiguration("not base64 !!") }
        assertEquals("SecretCipher", cipher.toString())
    }
}
