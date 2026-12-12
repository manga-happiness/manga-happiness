package app.mangahappiness.application

import app.mangahappiness.application.models.RunnerReleaseOverview

/**
 * Runner releases published by the project: checking the release origin, installing a verified
 * release and choosing which one the next runner start uses. Activation never interrupts the
 * running generation; the choice applies on the next start.
 */
interface RunnerReleases {
    /** The current choice and the result of the last check, without contacting the origin. */
    fun overview(): RunnerReleaseOverview

    /** Reads the release origin now (release list and signed manifests, never archives). */
    fun check(): RunnerReleaseOverview

    /** Downloads (when needed), verifies, stores and activates the eligible release [version]. */
    fun install(version: String): RunnerReleaseOverview

    /**
     * Installs and activates the highest eligible release of the last check when it is newer than
     * every release ever stored here; true when one was activated. A manual return to an older
     * version therefore stays until a newer release appears.
     */
    fun installAutomatically(): Boolean

    /** The next start uses the version that ran before the active one (a release or the bundled runner). */
    fun returnToPrevious(): RunnerReleaseOverview

    /** The next start uses the runner bundled in the image; stored releases stay available. */
    fun returnToBundled(): RunnerReleaseOverview
}
