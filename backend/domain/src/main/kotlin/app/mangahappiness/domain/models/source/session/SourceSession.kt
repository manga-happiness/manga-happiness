package app.mangahappiness.domain.models.source.session

data class SourceSession(
    val id: String,
    val sourceId: String,
    val generation: Long,
    val revision: Long,
    val status: String,
    val sourceRevision: String? = null,
    /** The session uses a User-Agent of its own instead of the shared one, and skips the automatic solver. */
    val ownUserAgent: Boolean = false,
    /** Null for a runner that does not tell it. */
    val userAgentOrigin: UserAgentOrigin? = null,
    /** The solver that delivers the source's pages now, because its site refuses the server. */
    val pageDelivery: SolverPageDelivery? = null,
)
