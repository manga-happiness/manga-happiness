package app.mangahappiness.application.models

/**
 * What a synchronization did for one connection: `sent` (the remote counter was raised),
 * `imported` (chapters were marked read here), `unchanged`, `ambiguous` (numbering cannot be
 * trusted) or `failed` with a public [error] code.
 */
data class TrackerSyncResult(
    val connectionId: String,
    val outcome: String,
    val remoteProgress: Int? = null,
    val markedRead: Int = 0,
    val error: String? = null,
) {
    companion object {
        const val SENT = "sent"
        const val IMPORTED = "imported"
        const val UNCHANGED = "unchanged"
        const val AMBIGUOUS = "ambiguous"
        const val FAILED = "failed"
    }
}
