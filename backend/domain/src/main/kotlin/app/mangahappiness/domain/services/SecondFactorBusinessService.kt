package app.mangahappiness.domain.services

import java.net.URLEncoder
import java.nio.ByteBuffer
import java.util.Locale
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * The rules of the second factor. A code is a TOTP of RFC 6238 (HMAC-SHA1, [DIGITS] digits, steps
 * of [STEP_SECONDS] seconds) accepted in the current step or one step on either side, and only in a
 * step after the last accepted one, so a seen code never works again. Recovery codes are
 * [RECOVERY_CODE_LENGTH] base32 characters, shown in two groups and compared without case, spaces or
 * hyphens.
 */
object SecondFactorBusinessService {
    const val STEP_SECONDS = 30L
    const val DIGITS = 6
    const val SECRET_BYTES = 20
    const val RECOVERY_CODES = 10
    const val RECOVERY_CODE_LENGTH = 10
    const val ISSUER = "Manga Happiness"
    private const val ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567"
    private val CODE = Regex("[0-9]{$DIGITS}")

    /** The TOTP step of [nowMillis]. */
    fun step(nowMillis: Long): Long = Math.floorDiv(nowMillis, STEP_SECONDS * 1000)

    /** The code of [secret] in [step] (RFC 4226 with the step as the counter). */
    fun code(
        secret: ByteArray,
        step: Long,
    ): String {
        val mac = Mac.getInstance("HmacSHA1")
        mac.init(SecretKeySpec(secret, "HmacSHA1"))
        val hash = mac.doFinal(ByteBuffer.allocate(Long.SIZE_BYTES).putLong(step).array())
        val offset = hash[hash.size - 1].toInt() and 0x0F
        val binary =
            ((hash[offset].toInt() and 0x7F) shl 24) or
                ((hash[offset + 1].toInt() and 0xFF) shl 16) or
                ((hash[offset + 2].toInt() and 0xFF) shl 8) or
                (hash[offset + 3].toInt() and 0xFF)
        return (binary % 1_000_000).toString().padStart(DIGITS, '0')
    }

    /**
     * The step [code] belongs to when it is the code of [secret] in the step of [nowMillis] or a
     * neighbouring one and that step comes after [lastStep]; `null` otherwise. Spaces in [code] are ignored.
     */
    fun acceptedStep(
        secret: ByteArray,
        code: String,
        nowMillis: Long,
        lastStep: Long?,
    ): Long? {
        val typed = code.filterNot(Char::isWhitespace)
        if (!CODE.matches(typed)) return null
        val now = step(nowMillis)
        return (now - 1..now + 1).firstOrNull { candidate ->
            (lastStep == null || candidate > lastStep) && constantTimeEquals(code(secret, candidate), typed)
        }
    }

    /** [bytes] in base32 without padding, as authenticator apps read secrets. */
    fun base32(bytes: ByteArray): String {
        val output = StringBuilder()
        var buffer = 0
        var bits = 0
        for (byte in bytes) {
            buffer = (buffer shl 8) or (byte.toInt() and 0xFF)
            bits += 8
            while (bits >= 5) {
                output.append(ALPHABET[(buffer shr (bits - 5)) and 0x1F])
                bits -= 5
            }
        }
        if (bits > 0) output.append(ALPHABET[(buffer shl (5 - bits)) and 0x1F])
        return output.toString()
    }

    /** The bytes of a base32 text without padding; [IllegalArgumentException] for any other character. */
    fun fromBase32(text: String): ByteArray {
        val output = java.io.ByteArrayOutputStream()
        var buffer = 0
        var bits = 0
        for (char in text.uppercase(Locale.ROOT)) {
            val value = ALPHABET.indexOf(char)
            require(value >= 0) { "Not base32" }
            buffer = (buffer shl 5) or value
            bits += 5
            if (bits >= 8) {
                output.write((buffer shr (bits - 8)) and 0xFF)
                bits -= 8
            }
        }
        return output.toByteArray()
    }

    /** The `otpauth://` address authenticator apps import, naming the account as `<username>@<host>`. */
    fun uri(
        secret: ByteArray,
        username: String,
        host: String,
    ): String {
        val label = encode("$ISSUER:$username${if (host.isEmpty()) "" else "@$host"}")
        return "otpauth://totp/$label?secret=${base32(secret)}&issuer=${encode(ISSUER)}&algorithm=SHA1&digits=$DIGITS&period=$STEP_SECONDS"
    }

    /** A recovery code of [RECOVERY_CODE_LENGTH] characters from [random] values (each 0..31), shown as `xxxxx-xxxxx`. */
    fun recoveryCode(random: IntArray): String {
        require(random.size == RECOVERY_CODE_LENGTH && random.all { it in 0..31 })
        val text = random.map { ALPHABET[it] }.joinToString("").lowercase(Locale.ROOT)
        return text.substring(0, RECOVERY_CODE_LENGTH / 2) + "-" + text.substring(RECOVERY_CODE_LENGTH / 2)
    }

    /** The form recovery codes are compared in, or `null` when [typed] cannot be one. */
    fun normalizedRecoveryCode(typed: String): String? {
        val text = typed.filterNot { it.isWhitespace() || it == '-' }.uppercase(Locale.ROOT)
        return text.takeIf { it.length == RECOVERY_CODE_LENGTH && it.all(ALPHABET::contains) }
    }

    private fun encode(value: String): String = URLEncoder.encode(value, Charsets.UTF_8).replace("+", "%20")

    private fun constantTimeEquals(
        expected: String,
        typed: String,
    ): Boolean = java.security.MessageDigest.isEqual(expected.toByteArray(), typed.toByteArray())
}
