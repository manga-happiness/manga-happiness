package app.mangahappiness.application.models

/** The OAuth client this deployment registered with a provider; its text form never shows the secret. */
class TrackerClient(
    val clientId: String,
    val clientSecret: String? = null,
) {
    override fun toString(): String = "TrackerClient(secret=${clientSecret != null})"
}
