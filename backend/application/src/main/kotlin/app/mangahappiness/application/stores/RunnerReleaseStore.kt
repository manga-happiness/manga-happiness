package app.mangahappiness.application.stores

import app.mangahappiness.application.models.RunnerReleaseRecord

/** Runner releases stored on this server and which one the next start uses. */
interface RunnerReleaseStore {
    fun releases(): List<RunnerReleaseRecord>

    /** Records a verified, stored release as available; a known hash is left as it is. */
    fun add(
        version: String,
        sha256: String,
        now: Long,
    )

    /**
     * Makes [sha256] the active release (null: the bundled runner), demoting the current one to
     * available and remembering it as the previous version of the new one.
     */
    fun activate(
        sha256: String?,
        now: Long,
    )

    /** Records the first start of [sha256] that completed its handshake. */
    fun markWorked(
        sha256: String,
        now: Long,
    )

    /** Rejects [sha256] with a stable [reason]; it stops being active. */
    fun reject(
        sha256: String,
        reason: String,
        now: Long,
    )
}
