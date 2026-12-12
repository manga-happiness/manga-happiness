package app.mangahappiness.application.models

/** The external account a credential belongs to: a stable id and a display name. */
data class TrackerAccount(
    val id: String,
    val name: String,
)
