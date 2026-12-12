package app.mangahappiness.application.stores

import app.mangahappiness.domain.models.download.OutputRemoval

/** Outputs recorded for removal with the change that left them without a downloaded chapter. */
interface OutputRemovalStore {
    /** Pending removals, oldest first. */
    fun removals(): List<OutputRemoval>

    /** Forgets [removal] after its output was deleted or found not to be the platform's. */
    fun finish(removal: OutputRemoval)
}
