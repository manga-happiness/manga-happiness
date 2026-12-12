package app.mangahappiness.application.models

import app.mangahappiness.domain.models.image.RealTimeConversionRule

/** A saved real-time conversion [rule]: its stable text [id] and the [revision] of its own content. */
data class RealTimeConversionRuleEntry(
    val id: String,
    val revision: Long,
    val rule: RealTimeConversionRule,
)
