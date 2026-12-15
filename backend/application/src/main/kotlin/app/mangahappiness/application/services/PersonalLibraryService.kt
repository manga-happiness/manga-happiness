package app.mangahappiness.application.services

import app.mangahappiness.application.models.EligibleLibraryPage
import app.mangahappiness.application.models.EligibleLibraryWork
import app.mangahappiness.application.models.LibraryCandidate
import app.mangahappiness.application.models.LibraryFilterScope
import app.mangahappiness.application.models.LibraryFilters
import app.mangahappiness.application.models.LibraryPage
import app.mangahappiness.application.models.PersonalLibraryMembership
import app.mangahappiness.application.models.PersonalLibrarySort
import app.mangahappiness.application.models.PersonalLibraryWork
import app.mangahappiness.application.models.StatusFilter
import app.mangahappiness.application.stores.CategoryStore
import app.mangahappiness.application.stores.PersonalLibraryStore
import app.mangahappiness.domain.models.library.Category

class PersonalLibraryService(
    private val store: PersonalLibraryStore,
    private val serverCategories: CategoryStore,
    private val covers: LibraryCoverService,
    private val management: ManagementService,
) {
    fun eligible(
        owner: String,
        query: String,
        categoryIds: Set<String>,
        page: Int,
        size: Int,
        status: StatusFilter? = null,
        hideNsfw: Boolean = false,
    ): EligibleLibraryPage {
        val memberships = if (categoryIds.isEmpty()) emptyMap() else serverCategories.memberships()
        val (pageWorks, hasMore, noCandidates, total) =
            selectLibraryPage(store.eligibleWorks(owner), query, page, size, { management.matchingLibraryIds(it, status) }, hideNsfw) {
                matchesLibraryCategory(memberships[it.libraryId].orEmpty(), categoryIds)
            }
        val stored = covers.stored(pageWorks.map { it.libraryId })
        val works =
            pageWorks.map {
                EligibleLibraryWork(
                    it.libraryId,
                    it.sourceId,
                    it.title,
                    management.libraryCoverUrl(it.libraryId, it.hasSourceCover, stored[it.libraryId]),
                )
            }
        return EligibleLibraryPage(works, hasMore, noCandidates && !store.hasServerWorks(), total)
    }

    fun affectedAccounts(libraryId: String): Long = store.affectedAccounts(libraryId)

    fun works(owner: String): List<PersonalLibraryWork> {
        val memberships = store.memberships(owner)
        val shared = serverCategories.memberships()
        val stored = covers.stored()
        return store.works(owner).map {
            PersonalLibraryWork(
                it.libraryId,
                it.canonicalSourceId,
                it.snapshot.details.manga.title,
                management.libraryCoverUrl(it, stored[it.libraryId]),
                shared[it.libraryId].orEmpty(),
                memberships[it.libraryId].orEmpty(),
            )
        }
    }

    fun worksPage(
        owner: String,
        query: String,
        serverCategoryIds: Set<String>,
        personalCategoryIds: Set<String>,
        page: Int,
        size: Int,
        status: StatusFilter? = null,
        hideNsfw: Boolean = false,
        sort: PersonalLibrarySort = PersonalLibrarySort.LATEST_RELEASE,
    ): LibraryPage<PersonalLibraryWork> {
        val shared = serverCategories.memberships()
        val memberships = store.memberships(owner)
        val (candidates, hasMore, libraryEmpty, total) =
            selectLibraryPage(
                store.candidates(owner),
                query,
                page,
                size,
                { management.matchingLibraryIds(it, status) },
                hideNsfw,
                order = { order(owner, it, sort) },
            ) {
                matchesLibraryCategory(shared[it.libraryId].orEmpty(), serverCategoryIds) &&
                    matchesLibraryCategory(memberships[it.libraryId].orEmpty(), personalCategoryIds)
            }
        val stored = covers.stored(candidates.map(LibraryCandidate::libraryId))
        val items =
            candidates.map {
                PersonalLibraryWork(
                    it.libraryId,
                    it.sourceId,
                    it.title,
                    management.libraryCoverUrl(it.libraryId, it.hasSourceCover, stored[it.libraryId]),
                    shared[it.libraryId].orEmpty(),
                    memberships[it.libraryId].orEmpty(),
                )
            }
        return LibraryPage(items, hasMore, libraryEmpty, total)
    }

    private fun order(
        owner: String,
        works: List<LibraryCandidate>,
        sort: PersonalLibrarySort,
    ): List<LibraryCandidate> {
        val titles = compareBy<LibraryCandidate>({ foldedLibraryTitle(it.title) }, { it.title })
        val ordered =
            when (sort) {
                PersonalLibrarySort.TITLE_ASC -> {
                    titles
                }

                PersonalLibrarySort.TITLE_DESC -> {
                    titles.reversed()
                }

                PersonalLibrarySort.LATEST_RELEASE -> {
                    val releases = store.latestReleases(owner, works.map { it.libraryId })
                    compareByDescending<LibraryCandidate> { releases[it.libraryId] }.then(titles)
                }
            }
        return works.sortedWith(ordered.thenBy { it.libraryId })
    }

    fun membership(
        owner: String,
        libraryId: String,
    ): PersonalLibraryMembership =
        PersonalLibraryMembership(store.contains(owner, libraryId), store.memberships(owner)[libraryId].orEmpty())

    fun add(
        owner: String,
        libraryIds: Set<String>,
    ) = store.add(owner, libraryIds)

    fun remove(
        owner: String,
        libraryId: String,
    ) = store.remove(owner, libraryId)

    fun categories(owner: String): List<Category> = store.categories(owner).sortedBy { it.key }

    fun createCategory(
        owner: String,
        name: String,
    ): Category = store.createCategory(owner, Category.name(name))

    fun renameCategory(
        owner: String,
        id: String,
        name: String,
    ): Category = store.renameCategory(owner, id, Category.name(name))

    fun removeCategory(
        owner: String,
        id: String,
    ) = store.removeCategory(owner, id)

    fun assign(
        owner: String,
        libraryId: String,
        categoryIds: Set<String>,
    ): Set<String> = store.assign(owner, libraryId, categoryIds)

    fun autoAdd(owner: String): Boolean = store.autoAdd(owner)

    fun filters(
        owner: String,
        scope: LibraryFilterScope,
    ): LibraryFilters = availableCategories(owner, store.filters(owner, scope))

    fun saveFilters(
        owner: String,
        scope: LibraryFilterScope,
        changes: LibraryFilters,
    ): LibraryFilters {
        val updated = store.saveFilters(owner, scope, availableCategories(owner, changes))
        return availableCategories(owner, updated)
    }

    private fun availableCategories(
        owner: String,
        filters: LibraryFilters,
    ): LibraryFilters =
        filters.copy(
            serverCategoryIds = keepAvailableCategories(filters.serverCategoryIds, serverCategories::categories),
            personalCategoryIds = keepAvailableCategories(filters.personalCategoryIds) { store.categories(owner) },
        )

    private fun keepAvailableCategories(
        selected: Set<String>?,
        categories: () -> List<Category>,
    ): Set<String>? {
        if (selected.isNullOrEmpty()) return selected
        val available = categories().mapTo(mutableSetOf(UNCATEGORIZED)) { it.id }
        return selected.intersect(available)
    }

    fun setAutoAdd(
        owner: String,
        enabled: Boolean,
    ) = store.setAutoAdd(owner, enabled)

    fun defaultCategories(owner: String): Set<String> = store.defaultCategories(owner)

    fun setDefaultCategories(
        owner: String,
        categoryIds: Set<String>,
    ): Set<String> = store.setDefaultCategories(owner, categoryIds)
}
