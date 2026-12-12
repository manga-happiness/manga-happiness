package app.mangahappiness.application.models

/**
 * A started OAuth authorization: single use, bound to the user session that started it and to the
 * redirect URI it was sent with, and valid until [expiresAt]. [connectionId] renews that connection.
 */
class TrackerAuthorization(
    val state: String,
    val userId: String,
    val sessionHash: String,
    val provider: String,
    val verifier: String,
    val redirectUri: String,
    val connectionId: String?,
    val expiresAt: Long,
) {
    override fun toString(): String = "TrackerAuthorization($provider, expiresAt=$expiresAt)"
}
