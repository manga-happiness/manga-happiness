package app.mangahappiness.application.models

import app.mangahappiness.domain.models.runner.RunnerReleaseState

/**
 * A runner release downloaded, verified and stored by its archive [sha256]. [previousSha256] is the
 * release that was active when this one was activated (null for the bundled runner); [workedAt] is
 * the first start that completed its handshake with it.
 */
data class RunnerReleaseRecord(
    val version: String,
    val sha256: String,
    val state: RunnerReleaseState,
    val downloadedAt: Long,
    val activatedAt: Long? = null,
    val previousSha256: String? = null,
    val workedAt: Long? = null,
    val rejectedAt: Long? = null,
    val rejectionReason: String? = null,
)
