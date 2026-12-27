package app.mangahappiness.domain

import app.mangahappiness.domain.services.SecondFactorBusinessService
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class SecondFactorRulesTest {
    private val secret = "12345678901234567890".toByteArray()

    @Test
    fun `codes follow the RFC 6238 SHA-1 vectors`() {
        // The RFC lists 8 digits; a 6-digit code is their last 6.
        val vectors =
            mapOf(
                59L to "287082",
                1_111_111_109L to "081804",
                1_111_111_111L to "050471",
                1_234_567_890L to "005924",
                2_000_000_000L to "279037",
                20_000_000_000L to "353130",
            )
        for ((seconds, expected) in vectors) {
            assertEquals(expected, SecondFactorBusinessService.code(secret, SecondFactorBusinessService.step(seconds * 1000)), "$seconds")
        }
    }

    @Test
    fun `a code is accepted in its step and one step around it`() {
        val now = 1_111_111_111_000L
        val step = SecondFactorBusinessService.step(now)
        val current = SecondFactorBusinessService.code(secret, step)
        assertEquals(step, SecondFactorBusinessService.acceptedStep(secret, current, now, null))
        assertEquals(step, SecondFactorBusinessService.acceptedStep(secret, current.chunked(3).joinToString(" "), now, null))
        // A phone 30 seconds ahead or behind.
        assertEquals(step, SecondFactorBusinessService.acceptedStep(secret, current, now + 30_000, null))
        assertEquals(step, SecondFactorBusinessService.acceptedStep(secret, current, now - 30_000, null))
        assertNull(SecondFactorBusinessService.acceptedStep(secret, current, now + 90_000, null))
        assertNull(SecondFactorBusinessService.acceptedStep(secret, "12345", now, null))
        assertNull(SecondFactorBusinessService.acceptedStep(secret, "abcdef", now, null))
    }

    @Test
    fun `a code of an already used step is refused`() {
        val now = 1_111_111_111_000L
        val step = SecondFactorBusinessService.step(now)
        val current = SecondFactorBusinessService.code(secret, step)
        assertNull(SecondFactorBusinessService.acceptedStep(secret, current, now, step))
        assertNull(SecondFactorBusinessService.acceptedStep(secret, SecondFactorBusinessService.code(secret, step - 1), now, step))
        val next = SecondFactorBusinessService.code(secret, step + 1)
        assertEquals(step + 1, SecondFactorBusinessService.acceptedStep(secret, next, now, step))
    }

    @Test
    fun `secrets round-trip through base32`() {
        assertEquals("GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ", SecondFactorBusinessService.base32(secret))
        assertTrue(SecondFactorBusinessService.fromBase32("gezdgnbvgy3tqojqgezdgnbvgy3tqojq").contentEquals(secret))
    }

    @Test
    fun `the otpauth address names the issuer and the account`() {
        val uri = SecondFactorBusinessService.uri(secret, "ana", "manga.example.org")
        assertEquals(
            "otpauth://totp/Manga%20Happiness%3Aana%40manga.example.org?secret=GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ" +
                "&issuer=Manga%20Happiness&algorithm=SHA1&digits=6&period=30",
            uri,
        )
    }

    @Test
    fun `recovery codes are compared without case, spaces or hyphens`() {
        val code = SecondFactorBusinessService.recoveryCode(IntArray(10) { it })
        assertEquals("abcde-fghij", code)
        assertEquals("ABCDEFGHIJ", SecondFactorBusinessService.normalizedRecoveryCode(code))
        assertEquals("ABCDEFGHIJ", SecondFactorBusinessService.normalizedRecoveryCode(" ABCDE fghij "))
        assertNull(SecondFactorBusinessService.normalizedRecoveryCode("abcde-fghi"))
        assertNull(SecondFactorBusinessService.normalizedRecoveryCode("abcde-fghi1"))
    }
}
