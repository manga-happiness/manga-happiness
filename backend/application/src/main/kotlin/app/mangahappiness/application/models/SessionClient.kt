package app.mangahappiness.application.models

/**
 * What a sign-in or request reports about its client: the effective [address], the browser's
 * [userAgent] as sent, and the [deviceToken] of its known-device cookie. The token is never logged.
 */
class SessionClient(
    val address: String,
    val userAgent: String? = null,
    val deviceToken: String? = null,
) {
    override fun toString(): String = "SessionClient($address)"
}
