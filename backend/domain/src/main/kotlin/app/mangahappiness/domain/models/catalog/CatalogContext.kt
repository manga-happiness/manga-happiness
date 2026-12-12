package app.mangahappiness.domain.models.catalog

import app.mangahappiness.domain.models.source.session.SourceSession

/** Contains public session revisions only; credentials remain in the runtime. */
data class CatalogContext(
    val sourceId: String,
    val preferences: Map<String, Any?>,
    val sessions: List<SourceSession>,
    val sourceRevision: String? = null,
)
