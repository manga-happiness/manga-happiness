package app.mangahappiness.application.services

import app.mangahappiness.application.models.LibraryCandidate
import app.mangahappiness.application.models.LibraryPage
import java.text.Normalizer
import java.util.Locale

private val marks = Regex("\\p{M}+")

internal fun foldedLibraryTitle(value: String): String =
    Normalizer.normalize(value, Normalizer.Form.NFKD).replace(marks, "").lowercase(Locale.ROOT)

internal fun selectLibraryPage(
    works: List<LibraryCandidate>,
    query: String,
    page: Int,
    size: Int,
    matchingStatuses: (List<String>) -> Set<String> = { it.toSet() },
    hideNsfw: Boolean = false,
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
            .filter { (_, folded) -> folded.contains(needle) }
            .toList()
    val statusIds = matchingStatuses(matchingTitles.map { it.first.libraryId })
    val ordered =
        matchingTitles
            .filter { it.first.libraryId in statusIds }
            .sortedWith(compareBy({ it.second }, { it.first.title }, { it.first.libraryId }))
    val matching =
        ordered
            .drop((page - 1) * size)
            .take(size + 1)
            .map { it.first }
            .toList()
    return LibraryPage(matching.take(size), matching.size > size, works.isEmpty(), ordered.size)
}

internal fun matchesLibraryCategory(
    assigned: Set<String>,
    selected: Set<String>,
): Boolean = selected.isEmpty() || if (assigned.isEmpty()) "UNCATEGORIZED" in selected else assigned.any(selected::contains)
