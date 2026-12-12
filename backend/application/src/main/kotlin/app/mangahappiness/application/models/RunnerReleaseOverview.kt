package app.mangahappiness.application.models

/**
 * The runner versions of this server: [unavailable] is the stable reason updates cannot work here
 * (development command, no release origin, no public key), null when they can. [activeVersion] is
 * the release the next start uses, null for the bundled runner ([bundledVersion]). [previous]
 * tells whether a return to the previous version is possible and [previousVersion] names it (null
 * for the bundled runner). [offers] come from the last check, highest first; [rejected] are the
 * releases rolled back after failing to start.
 */
data class RunnerReleaseOverview(
    val unavailable: String?,
    val bundledVersion: String?,
    val activeVersion: String?,
    val previous: Boolean,
    val previousVersion: String?,
    val lastCheckAt: Long?,
    val lastCheckError: String?,
    val offers: List<RunnerReleaseOffer>,
    val rejected: List<RunnerReleaseRecord>,
) {
    /** The highest eligible offer newer than the active version, if any. */
    val update: RunnerReleaseOffer? get() = offers.firstOrNull { it.eligible && it.newer && !it.active }
}
