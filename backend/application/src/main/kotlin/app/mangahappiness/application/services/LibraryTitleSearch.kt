package app.mangahappiness.application.services

import app.mangahappiness.application.models.LibraryCandidate
import app.mangahappiness.application.models.LibraryPage
import app.mangahappiness.domain.services.WorkTitleBusinessService

internal fun foldedLibraryTitle(value: String): String = WorkTitleBusinessService.folded(value)

/** Whether a library search for the already folded [needle] finds this work, by its name or by any alternative one. */
internal fun LibraryCandidate.named(needle: String): Boolean =
    WorkTitleBusinessService.matches(foldedLibraryTitle(title), alternativeTitles, needle)

internal fun selectLibraryPage(
    works: List<LibraryCandidate>,
    query: String,
    page: Int,
    size: Int,
    matchingStatuses: (List<String>) -> Set<String> = { it.toSet() },
    hideNsfw: Boolean = false,
    order: ((List<LibraryCandidate>) -> List<LibraryCandidate>)? = null,
    matchesCategories: (LibraryCandidate) -> Boolean,
): LibraryPage<LibraryCandidate> {
    require(page in 1..1_000_000 && size in 1..100 && query.length <= 200)
    val needle = foldedLibraryTitle(query.trim())
    val matchingTitles =
        works
            .asSequence()
            .filter { !hideNsfw || !it.nsfw }
            .filter(matchesCategories)
            .map { it to foldedLibraryTitle(it.title) }
            .filter { (work, folded) -> WorkTitleBusinessService.matches(folded, work.alternativeTitles, needle) }
            .toList()
    val statusIds = matchingStatuses(matchingTitles.map { it.first.libraryId })
    val matches = matchingTitles.filter { it.first.libraryId in statusIds }
    val ordered =
        order?.invoke(matches.map { it.first })
            ?: matches.sortedWith(compareBy({ it.second }, { it.first.title }, { it.first.libraryId })).map { it.first }
    val matching =
        ordered
            .drop((page - 1) * size)
            .take(size + 1)
            .toList()
    return LibraryPage(matching.take(size), matching.size > size, works.isEmpty(), ordered.size)
}

internal fun matchesLibraryCategory(
    assigned: Set<String>,
    selected: Set<String>,
): Boolean = selected.isEmpty() || if (assigned.isEmpty()) UNCATEGORIZED in selected else assigned.any(selected::contains)

internal const val UNCATEGORIZED = "UNCATEGORIZED"
