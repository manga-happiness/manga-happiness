package app.mangahappiness.application.models

import app.mangahappiness.domain.models.source.session.Intervention
import app.mangahappiness.domain.models.source.session.SourceSession

data class RuntimeState(
    val sessions: List<SourceSession>,
    val interventions: List<Intervention>,
)
