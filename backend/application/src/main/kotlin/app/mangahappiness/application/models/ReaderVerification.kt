package app.mangahappiness.application.models

/** The only intervention data the reader exposes: its id, runner state and expiry. */
data class ReaderVerification(
    val id: String,
    val state: String,
    val expiresAt: Long?,
)
