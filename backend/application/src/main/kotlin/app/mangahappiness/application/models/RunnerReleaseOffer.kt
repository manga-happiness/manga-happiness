package app.mangahappiness.application.models

import app.mangahappiness.domain.models.runner.RunnerIneligibility

/**
 * A published release found by the last check, inside the backend's range: eligible, or not with
 * its [ineligibility]; whether it is already stored here, active, and newer than the version the
 * next start uses.
 */
data class RunnerReleaseOffer(
    val version: String,
    val ineligibility: RunnerIneligibility?,
    val downloaded: Boolean,
    val active: Boolean,
    val newer: Boolean,
) {
    val eligible: Boolean get() = ineligibility == null
}
