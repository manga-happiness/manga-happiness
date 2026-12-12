package app.mangahappiness.domain.models.apikey

/**
 * An automation the OPDS reading of a key may trigger: readahead downloads, the automatic removal
 * after reading, or the send to one tracker connection of the key owner, by its stable id.
 */
sealed class OpdsAutomation(
    val wire: String,
) {
    data object Readahead : OpdsAutomation("readahead")

    data object Removal : OpdsAutomation("removal")

    data class Tracker(
        val connectionId: String,
    ) : OpdsAutomation("$TRACKER_PREFIX$connectionId")

    override fun toString(): String = wire

    companion object {
        private const val TRACKER_PREFIX = "tracker:"
        private val CONNECTION_ID = Regex("[A-Za-z0-9_-]{1,64}")

        fun fromWire(value: String): OpdsAutomation =
            when {
                value == Readahead.wire -> {
                    Readahead
                }

                value == Removal.wire -> {
                    Removal
                }

                value.startsWith(TRACKER_PREFIX) && CONNECTION_ID.matches(value.removePrefix(TRACKER_PREFIX)) -> {
                    Tracker(value.removePrefix(TRACKER_PREFIX))
                }

                else -> {
                    throw ReadingApiKeyRuleViolation(ReadingApiKeyRuleViolation.INVALID_AUTOMATION)
                }
            }
    }
}
