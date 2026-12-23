package app.mangahappiness.application.stores

import app.mangahappiness.application.models.PendingUpdateError

/**
 * The library works whose latest chapter check failed, at most one error per work. Checks record
 * them through [ChapterCheckStore.record], and every update of a work's chapter list deletes its own.
 */
interface LibraryUpdateErrorStore {
    /** Every pending error, in no particular order. */
    fun pending(): List<PendingUpdateError>

    fun count(): Int

    /**
     * Deletes the errors of [libraryIds] that failed up to [asOf]; answers how many. A work that
     * also waits for a verification keeps waiting.
     */
    fun clear(
        libraryIds: Collection<String>,
        asOf: Long,
    ): Int

    /** The verifications a pending error or a run item waits for. */
    fun waitingInterventions(): Set<String>

    /**
     * Settles what waited for [interventionId], in one transaction. With [code] the works that
     * waited failed at [at] for that reason, in their runs too; without it the verification was
     * resolved and they only stop waiting. Answers the works that failed.
     */
    fun endWaiting(
        interventionId: String,
        code: String?,
        at: Long,
    ): Set<String>
}
