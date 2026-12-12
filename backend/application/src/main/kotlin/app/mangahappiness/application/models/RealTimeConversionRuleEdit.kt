package app.mangahappiness.application.models

import app.mangahappiness.domain.models.image.RealTimeConversionRule

/** One [rule] of a list being saved: [id] keeps a saved rule, null adds a new one. */
data class RealTimeConversionRuleEdit(
    val id: String?,
    val rule: RealTimeConversionRule,
)
