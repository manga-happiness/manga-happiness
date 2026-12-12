package app.mangahappiness.application.stores

import app.mangahappiness.domain.models.library.WorkNsfw

/** The NSFW classification of server library works and the server setting that drives it at admission. */
interface WorkClassificationStore {
    /** Whether an admission copies its source's `nsfw` into the work; on by default. */
    fun propagateSourceNsfw(): Boolean

    /** Changes the setting for later admissions only; works already in the library keep their values. */
    fun savePropagateSourceNsfw(propagate: Boolean)

    /**
     * Sets the classification of the work [libraryId] to [value] when it is still [expected];
     * false when another write changed it first. Fails with `LIBRARY_NOT_FOUND` without the work.
     */
    fun classify(
        libraryId: String,
        expected: WorkNsfw,
        value: WorkNsfw,
    ): Boolean

    /** Classifies every current work as No in one write; returns how many works changed. */
    fun disableAll(): Int
}
