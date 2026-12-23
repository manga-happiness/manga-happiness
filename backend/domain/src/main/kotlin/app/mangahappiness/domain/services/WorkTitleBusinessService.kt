package app.mangahappiness.domain.services

import app.mangahappiness.domain.models.catalog.Manga
import app.mangahappiness.domain.models.library.LibraryRuleViolation
import app.mangahappiness.domain.models.library.WorkMetadataEdit
import app.mangahappiness.domain.models.library.WorkTitle
import app.mangahappiness.domain.models.library.WorkTitleOrigin
import java.text.Normalizer
import java.util.Locale

/**
 * The names of a library work: how searches compare them and how the alternative ones follow the
 * source, the edits and the migrations. A work holds each name once, by its [folded] form.
 */
object WorkTitleBusinessService {
    const val MAX_TITLE = 500
    const val MAX_DESCRIPTION = 20_000

    /** How many names people may add to one work. */
    const val MAX_ADDED = 100

    /** How many alternative names of a source are kept. */
    const val MAX_INFORMED = 100

    private val marks = Regex("\\p{M}+")

    /** Typographic apostrophes, quotes and dashes, which NFKD keeps apart from their ASCII forms. */
    private val apostrophes = Regex("[\u2018\u2019\u201A\u201B\u2032\u2035\u02B9\u02BB\u02BC\u02BD\u02BE\u02BF\u02C8\u0060\u00B4]")
    private val quotes = Regex("[\u201C\u201D\u201E\u201F\u2033\u2036\u00AB\u00BB]")
    private val dashes = Regex("[\u2010\u2011\u2012\u2013\u2014\u2015\u2212\uFE58\uFE63]")

    /**
     * A name as library searches compare and order it: without case or accents, and with typographic
     * apostrophes, quotes and dashes as their ASCII forms, so `Academy’s` and `Academy's` match each other.
     */
    fun folded(value: String): String =
        Normalizer
            .normalize(value, Normalizer.Form.NFKD)
            .replace(marks, "")
            .replace(apostrophes, "'")
            .replace(quotes, "\"")
            .replace(dashes, "-")
            .lowercase(Locale.ROOT)

    /** The alternative names a source informed that are kept: not blank, not too long, each one once. */
    fun informed(titles: List<String>): List<String> =
        titles
            .asSequence()
            .map(String::trim)
            .filter { it.isNotEmpty() && it.length <= MAX_TITLE }
            .distinctBy(::folded)
            .take(MAX_INFORMED)
            .toList()

    /**
     * [current] after the source informed [source]: its names are the source's title and alternative
     * names, those a person added or removed stay as they are, and the ones it no longer informs go.
     */
    fun fromSource(
        current: List<WorkTitle>,
        source: Manga,
    ): List<WorkTitle> {
        val kept = current.filter { it.origin == WorkTitleOrigin.MANUAL || it.removed }
        val known = kept.mapTo(mutableSetOf()) { folded(it.title) }
        val fresh = namesOf(source).filter { known.add(folded(it)) }.map { WorkTitle(it, WorkTitleOrigin.SOURCE) }
        return fresh + kept
    }

    /** [current] once a person changed the shown name from [before] to [after]: the previous one keeps finding the work. */
    fun renamed(
        current: List<WorkTitle>,
        before: String,
        after: String,
    ): List<WorkTitle> {
        val previous = folded(before)
        if (before.isBlank() || previous == folded(after)) return current
        return ordered(current.filterNot { folded(it.title) == previous } + WorkTitle(before, WorkTitleOrigin.MANUAL))
    }

    /**
     * [current] after [edit] of a work that showed [before] and shows [after] now. A name of the
     * source the person took out of the list is remembered as removed, one a person had added is
     * deleted, and a name that is not among the work's is added.
     */
    fun edited(
        current: List<WorkTitle>,
        source: Manga,
        before: String,
        after: String,
        edit: WorkMetadataEdit,
    ): List<WorkTitle> {
        val names = fromSource(current, source)
        val shown = setOf(folded(before), folded(after))
        val informed = namesOf(source).mapTo(mutableSetOf(), ::folded)
        val wanted = linkedMapOf<String, String>()
        edit.alternativeTitles.map(String::trim).forEach { wanted.putIfAbsent(folded(it), it) }
        val kept =
            names.mapNotNull { name ->
                val key = folded(name.title)
                val asked = wanted.remove(key)
                when {
                    // The shown names are not in the list the person saw, so their absence removes nothing.
                    key in shown -> name

                    asked != null && name.removed -> WorkTitle(asked, WorkTitleOrigin.MANUAL)

                    asked != null -> if (name.origin == WorkTitleOrigin.MANUAL) name.copy(title = asked) else name

                    name.removed -> name

                    key in informed -> WorkTitle(name.title, WorkTitleOrigin.SOURCE, removed = true)

                    name.origin == WorkTitleOrigin.SOURCE -> name.copy(removed = true)

                    else -> null
                }
            }
        val added = wanted.filterKeys { it !in shown }.values.map { WorkTitle(it, WorkTitleOrigin.MANUAL) }
        if (added.isNotEmpty() && kept.count { it.origin == WorkTitleOrigin.MANUAL } + added.size > MAX_ADDED) {
            throw LibraryRuleViolation(TOO_MANY_TITLES)
        }
        return ordered(renamed(kept + added, before, after))
    }

    /** The alternative names a work named [title] shows: neither the removed ones nor its own name. */
    fun visible(
        titles: List<WorkTitle>,
        title: String,
    ): List<String> {
        val shown = folded(title)
        return titles.filter { !it.removed && folded(it.title) != shown }.map { it.title }
    }

    /** Whether [names] or the shown name contain [needle], a text already [folded]. */
    fun matches(
        title: String,
        names: List<String>,
        needle: String,
    ): Boolean = title.contains(needle) || names.any { it.contains(needle) }

    /** Refuses a name or description outside the limits; both arrive as the person wrote them. */
    fun validate(edit: WorkMetadataEdit) {
        if (edit.title != null && (edit.title.isBlank() || edit.title.length > MAX_TITLE)) throw LibraryRuleViolation(INVALID_TITLE)
        if ((edit.description?.length ?: 0) > MAX_DESCRIPTION) throw LibraryRuleViolation(INVALID_DESCRIPTION)
        if (edit.alternativeTitles.any { it.isBlank() || it.trim().length > MAX_TITLE }) throw LibraryRuleViolation(INVALID_TITLE)
    }

    /** The names the source informs first, so an edit leaves them as the next refresh does. */
    private fun ordered(titles: List<WorkTitle>): List<WorkTitle> =
        titles.partition { it.origin == WorkTitleOrigin.SOURCE && !it.removed }.let { (informed, others) -> informed + others }

    private fun namesOf(source: Manga): List<String> = listOf(source.title).filter(String::isNotBlank) + informed(source.alternateTitles)

    const val INVALID_TITLE = "INVALID_WORK_TITLE"
    const val INVALID_DESCRIPTION = "INVALID_WORK_DESCRIPTION"
    const val TOO_MANY_TITLES = "TOO_MANY_WORK_TITLES"
}
