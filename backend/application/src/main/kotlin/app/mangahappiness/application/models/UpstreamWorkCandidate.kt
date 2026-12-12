package app.mangahappiness.application.models

/** What `toUpstream` answered: the upstream URL of the work and of each chapter ID, null when not converted. */
data class UpstreamWorkCandidate(
    val key: String,
    val url: String?,
    val chapters: Map<String, String?>,
)
