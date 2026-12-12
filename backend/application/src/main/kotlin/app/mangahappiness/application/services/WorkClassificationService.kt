package app.mangahappiness.application.services

import app.mangahappiness.application.SourceFailure
import app.mangahappiness.application.repositories.LibraryRepository
import app.mangahappiness.application.stores.WorkClassificationStore
import app.mangahappiness.domain.models.library.WorkNsfw
import app.mangahappiness.domain.services.WorkNsfwBusinessService

/**
 * The NSFW classification of server library works: curators edit one work, administrators choose
 * whether admissions copy the source's value and can classify every current work as No. None of it
 * blocks opening a work; it only decides what lists hide.
 */
class WorkClassificationService(
    private val store: WorkClassificationStore,
    private val library: LibraryRepository,
) {
    fun propagateSourceNsfw(): Boolean = store.propagateSourceNsfw()

    fun savePropagateSourceNsfw(propagate: Boolean): Boolean = propagate.also(store::savePropagateSourceNsfw)

    /**
     * Classifies the work and returns whether it is NSFW now; fails with `STALE_WORK_NSFW` when its
     * classification is no longer [expected].
     */
    fun classify(
        libraryId: String,
        expected: WorkNsfw,
        value: WorkNsfw,
    ): Boolean {
        if (!store.classify(libraryId, expected, value)) throw SourceFailure("STALE_WORK_NSFW")
        return library.entryById(libraryId)?.let(WorkNsfwBusinessService::effective) ?: throw SourceFailure("LIBRARY_NOT_FOUND")
    }

    fun disableAll(): Int = store.disableAll()
}
