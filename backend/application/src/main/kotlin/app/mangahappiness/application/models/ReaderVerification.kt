package app.mangahappiness.application.models

/** The only intervention data the reader exposes: its id, runner state, expiry and, once ended, why. */
data class ReaderVerification(
    val id: String,
    val state: String,
    val expiresAt: Long?,
    val endReason: String? = null,
)
