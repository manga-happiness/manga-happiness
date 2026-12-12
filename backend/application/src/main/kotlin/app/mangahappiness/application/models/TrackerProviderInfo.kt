package app.mangahappiness.application.models

/** A provider as the interface lists it: unavailable ones are shown but cannot be connected. */
data class TrackerProviderInfo(
    val id: String,
    val name: String,
    val authKind: TrackerAuthKind,
    val available: Boolean,
)
