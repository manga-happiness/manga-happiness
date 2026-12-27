package app.mangahappiness.application.models

/**
 * A second-factor setup waiting for its first code: the [secret] in base32 and the `otpauth://`
 * [uri] authenticator apps import. Shown only to the account owner, never logged.
 */
class SecondFactorEnrollment(
    val secret: String,
    val uri: String,
    val expiresAt: Long,
) {
    override fun toString(): String = "SecondFactorEnrollment(redacted)"
}
