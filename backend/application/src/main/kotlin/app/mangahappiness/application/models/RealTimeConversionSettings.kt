package app.mangahappiness.application.models

/**
 * The saved real-time conversion settings: the ordered [rules], the [revision] every save checks and
 * advances (rules and limit together), the saved limit of simultaneous conversions [slots] and whether
 * the images inside whole CBZ files delivered by OPDS follow the OPDS rule too ([convertOpdsArchives]).
 */
data class RealTimeConversionSettings(
    val revision: Long,
    val slots: Int,
    val rules: List<RealTimeConversionRuleEntry>,
    val convertOpdsArchives: Boolean = true,
)
