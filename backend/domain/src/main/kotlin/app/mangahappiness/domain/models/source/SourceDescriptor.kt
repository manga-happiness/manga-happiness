package app.mangahappiness.domain.models.source

/**
 * A source as its manifest declares it. [capabilities] holds the boolean capabilities;
 * [upstreamIdentity] is the optional identity conversion mode (`offline` or `online`) and
 * [upstreamSourceId] the Tachiyomi/Mihon source ID (as text) of the upstream the source ports.
 * [acceptedUpstreamSourceIds] lists other Tachiyomi/Mihon IDs the source accepts (earlier versions,
 * former names or, for an original source, the equivalent extension).
 */
data class SourceDescriptor(
    val id: String,
    val name: String,
    val language: String,
    val version: String,
    val capabilities: Map<String, Boolean>,
    val sourceRevision: String? = null,
    val upstreamSourceId: String? = null,
    val upstreamIdentity: String? = null,
    val acceptedUpstreamSourceIds: List<String> = emptyList(),
    val minimumSdk: String? = null,
) {
    /** The ID a Mihon export writes: [upstreamSourceId], else the first accepted ID. */
    val primaryUpstreamSourceId: String? get() = upstreamSourceId ?: acceptedUpstreamSourceIds.firstOrNull()

    /** Every Tachiyomi/Mihon ID of the source: the primary one and the accepted ones. */
    val upstreamSourceIds: Set<String> get() = listOfNotNull(upstreamSourceId).toSet() + acceptedUpstreamSourceIds

    companion object {
        val UPSTREAM_IDENTITY_MODES = setOf("offline", "online")
    }
}
