package app.mangahappiness.application.models

import app.mangahappiness.domain.models.source.session.SolverPageDelivery
import app.mangahappiness.domain.models.source.session.SourceSession
import app.mangahappiness.domain.models.source.session.UserAgentOrigin

data class SessionView(
    val id: String,
    val sourceId: String,
    val generation: Long,
    val revision: Long,
    val sourceRevision: String?,
    /** The source uses a User-Agent of its own instead of the shared one, and skips the automatic solver. */
    val ownUserAgent: Boolean = false,
    val userAgentOrigin: UserAgentOrigin? = null,
    val pageDelivery: SolverPageDelivery? = null,
) {
    constructor(session: SourceSession) : this(
        session.id,
        session.sourceId,
        session.generation,
        session.revision,
        session.sourceRevision,
        session.ownUserAgent,
        session.userAgentOrigin,
        session.pageDelivery,
    )
}
