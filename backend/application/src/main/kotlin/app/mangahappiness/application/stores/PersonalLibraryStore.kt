package app.mangahappiness.application.stores

import app.mangahappiness.application.models.LibraryCandidate
import app.mangahappiness.application.models.LibraryFilterScope
import app.mangahappiness.application.models.LibraryFilters
import app.mangahappiness.domain.models.library.Category
import app.mangahappiness.domain.models.library.LibraryEntry

interface PersonalLibraryStore {
    fun works(owner: String): List<LibraryEntry>

    fun candidates(owner: String): List<LibraryCandidate>

    fun latestReleases(
        owner: String,
        libraryIds: List<String>,
    ): Map<String, java.time.Instant>

    fun eligibleWorks(owner: String): List<LibraryCandidate>

    fun hasServerWorks(): Boolean

    fun affectedAccounts(libraryId: String): Long

    fun memberships(owner: String): Map<String, Set<String>>

    fun contains(
        owner: String,
        libraryId: String,
    ): Boolean

    /** Links the works; only the links it creates take the account's default personal categories. */
    fun add(
        owner: String,
        libraryIds: Set<String>,
    )

    fun remove(
        owner: String,
        libraryId: String,
    )

    fun categories(owner: String): List<Category>

    fun createCategory(
        owner: String,
        name: String,
    ): Category

    fun renameCategory(
        owner: String,
        id: String,
        name: String,
    ): Category

    fun removeCategory(
        owner: String,
        id: String,
    )

    fun assign(
        owner: String,
        libraryId: String,
        categoryIds: Set<String>,
    ): Set<String>

    fun autoAdd(owner: String): Boolean

    fun filters(
        owner: String,
        scope: LibraryFilterScope,
    ): LibraryFilters

    fun saveFilters(
        owner: String,
        scope: LibraryFilterScope,
        changes: LibraryFilters,
    ): LibraryFilters

    fun setAutoAdd(
        owner: String,
        enabled: Boolean,
    )

    /** The account's default personal categories, given to every link it gains. */
    fun defaultCategories(owner: String): Set<String>

    /** Replaces the account's defaults; an ID that is not a category of the account fails with `CATEGORY_NOT_FOUND`. */
    fun setDefaultCategories(
        owner: String,
        categoryIds: Set<String>,
    ): Set<String>
}
