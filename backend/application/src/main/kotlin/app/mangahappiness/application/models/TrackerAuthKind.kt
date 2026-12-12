package app.mangahappiness.application.models

/** How a provider authenticates: an OAuth redirect or a password exchanged once. */
enum class TrackerAuthKind(
    val wire: String,
) {
    OAUTH("oauth"),
    PASSWORD("password"),
}
