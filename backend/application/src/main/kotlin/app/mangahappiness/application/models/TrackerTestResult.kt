package app.mangahappiness.application.models

/** `valid` with the account name, `invalid` (refused or expired credential) or `unavailable` (service down). */
data class TrackerTestResult(
    val result: String,
    val accountName: String? = null,
) {
    companion object {
        const val VALID = "valid"
        const val INVALID = "invalid"
        const val UNAVAILABLE = "unavailable"
    }
}
