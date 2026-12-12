package app.mangahappiness.domain.models.tracker

/** Whether the stored credential was last accepted by the provider, or must be authenticated again. */
enum class TrackerConnectionState(
    val wire: String,
) {
    CONNECTED("connected"),
    EXPIRED("expired"),
    ;

    companion object {
        fun fromWire(value: String): TrackerConnectionState =
            entries.firstOrNull { it.wire == value } ?: throw TrackerRuleViolation(TrackerRuleViolation.INVALID_CONNECTION)
    }
}
