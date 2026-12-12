package app.mangahappiness.domain.services

/**
 * Tachiyomi/Mihon source IDs a manifest declares, checked as the SDK checks them: an accepted ID is
 * the canonical decimal of a signed 64-bit integer (no leading zeros or plus sign), and the list
 * holds 1–16 unique IDs that never repeat `upstream.sourceId`.
 */
object UpstreamSourceIdBusinessService {
    const val MAX_ACCEPTED_IDS = 16
    private val decimal = Regex("^(0|-?[1-9][0-9]{0,18})$")

    fun isSourceId(value: String): Boolean = decimal.matches(value) && value.toLongOrNull() != null

    fun validAccepted(
        ids: List<String>,
        primary: String?,
    ): Boolean =
        ids.size in 1..MAX_ACCEPTED_IDS &&
            ids.all(::isSourceId) &&
            ids.toSet().size == ids.size &&
            primary !in ids
}
