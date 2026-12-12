package app.mangahappiness.application.models

/**
 * A provider credential, kept only in the private credential store. [expiresAt] is in epoch
 * milliseconds when the provider gave a lifetime. Its text form never shows the secrets.
 */
class TrackerCredentials(
    val accessToken: String,
    val refreshToken: String? = null,
    val expiresAt: Long? = null,
) {
    override fun toString(): String = "TrackerCredentials(expiresAt=$expiresAt)"
}
