package app.mangahappiness.application.models

/**
 * The real-time conversion settings as the administration screen shows them: the saved [settings],
 * the ids of the enabled rules that are never effective ([unused]) and the largest limit of
 * simultaneous conversions this server accepts ([maxSlots]).
 */
data class RealTimeConversionView(
    val settings: RealTimeConversionSettings,
    val unused: Set<String>,
    val maxSlots: Int,
)
