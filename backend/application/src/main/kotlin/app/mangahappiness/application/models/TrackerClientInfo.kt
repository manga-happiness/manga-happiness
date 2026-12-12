package app.mangahappiness.application.models

/**
 * A provider client as administrators see it: the client id, and only whether a secret is set. A
 * provider that is not [required] (Kitsu) needs nothing on the server and is listed only to say so.
 */
data class TrackerClientInfo(
    val provider: String,
    val name: String,
    val clientId: String?,
    val secretSet: Boolean,
    val required: Boolean = true,
)
