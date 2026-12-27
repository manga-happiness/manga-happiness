package app.mangahappiness.application.models

/**
 * The stored second factor of an account: its TOTP [secret] (raw bytes, decrypted), when its setup
 * started, when it was confirmed (null while pending) and the last accepted step.
 */
class SecondFactorState(
    val secret: ByteArray,
    val startedAt: Long,
    val confirmedAt: Long?,
    val lastStep: Long?,
) {
    val active: Boolean get() = confirmedAt != null

    override fun toString(): String = "SecondFactorState(active=$active, redacted)"
}
