package app.mangahappiness.application.services

import app.mangahappiness.application.models.LibraryCandidate
import app.mangahappiness.application.models.LibraryPage
import java.text.Normalizer
import java.util.Locale

private val marks = Regex("\\p{M}+")

/** Typographic apostrophes, quotes and dashes, which NFKD keeps apart from their ASCII forms. */
private val apostrophes = Regex("[\u2018\u2019\u201A\u201B\u2032\u2035\u02B9\u02BB\u02BC\u02BD\u02BE\u02BF\u02C8\u0060\u00B4]")
private val quotes = Regex("[\u201C\u201D\u201E\u201F\u2033\u2036\u00AB\u00BB]")
private val dashes = Regex("[\u2010\u2011\u2012\u2013\u2014\u2015\u2212\uFE58\uFE63]")

/**
 * A title as library searches compare and order it: without case or accents, and with
 * typographic apostrophes, quotes and dashes as their ASCII forms, so `Academy’s` and
 * `Academy's` match each other.
 */
internal fun foldedLibraryTitle(value: String): String =
    Normalizer
        .normalize(value, Normalizer.Form.NFKD)
        .replace(marks, "")
        .replace(apostrophes, "'")
        .replace(quotes, "\"")
        .replace(dashes, "-")
        .lowercase(Locale.ROOT)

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
            .filter { (_, folded) -> folded.contains(needle) }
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
