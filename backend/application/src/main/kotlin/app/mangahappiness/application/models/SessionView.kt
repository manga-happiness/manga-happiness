package app.mangahappiness.application.models

import app.mangahappiness.domain.models.source.session.SourceSession

data class SessionView(
    val id: String,
    val sourceId: String,
    val generation: Long,
    val revision: Long,
    val sourceRevision: String?,
) {
    constructor(session: SourceSession) : this(session.id, session.sourceId, session.generation, session.revision, session.sourceRevision)
}
