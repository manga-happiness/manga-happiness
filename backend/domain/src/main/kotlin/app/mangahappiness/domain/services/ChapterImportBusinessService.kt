package app.mangahappiness.domain.services

import app.mangahappiness.domain.models.catalog.ChapterNumber
import app.mangahappiness.domain.models.imports.AssignmentOrigin
import app.mangahappiness.domain.models.imports.ChapterImportItem
import app.mangahappiness.domain.models.imports.ImportAssignment
import app.mangahappiness.domain.models.imports.ImportItemKind
import app.mangahappiness.domain.models.imports.ImportedChapterIdentity
import app.mangahappiness.domain.models.imports.SuggestionLayer
import app.mangahappiness.domain.models.library.ChapterKeys
import app.mangahappiness.domain.models.library.LibraryChapter
import app.mangahappiness.domain.models.library.LibraryEntry
import java.math.BigInteger
import java.text.Normalizer
import java.util.Locale

/**
 * Rules of the chapter import: the order of images inside an item, how an item is identified or
 * suggested, how its chapter is matched by canonical number and when the review can be confirmed.
 * A suggestion never becomes an assignment here; only a platform manifest or a user choice does.
 */
object ChapterImportBusinessService {
    /** Why a review cannot be confirmed. */
    enum class Blocker {
        NOTHING_MARKED,
        PENDING_ITEMS,
        CONFLICTS,
    }

    private val digits = Regex("""\d+|\D+""")
    private val mihonSource = Regex("""^.+ \((?:[A-Za-z]{2,3}(?:[-_][A-Za-z0-9]{2,8})*|ALL|all)\)$""")
    private val archiveExtension = Regex("""\.(?:cbz|zip)$""", RegexOption.IGNORE_CASE)
    private val marks = Regex("""\p{M}+""")
    private val separators = Regex("""[^\p{L}\p{N}]+""")

    /**
     * Natural order of names inside an item: runs of digits compare by value, the rest without case,
     * so `1.jpg`, `2.jpg`, `10.jpg` keep that order. Ties fall back to the exact text.
     */
    val naturalOrder: Comparator<String> =
        Comparator { left, right ->
            val a = digits.findAll(left).map { it.value }.toList()
            val b = digits.findAll(right).map { it.value }.toList()
            for (index in 0 until minOf(a.size, b.size)) {
                val x = a[index]
                val y = b[index]
                val compared =
                    if (x[0].isDigit() && y[0].isDigit()) {
                        BigInteger(x).compareTo(BigInteger(y)).takeIf { it != 0 } ?: x.length.compareTo(y.length)
                    } else {
                        x.lowercase(Locale.ROOT).compareTo(y.lowercase(Locale.ROOT))
                    }
                if (compared != 0) return@Comparator compared
            }
            a.size.compareTo(b.size).takeIf { it != 0 } ?: left.compareTo(right)
        }

    /** A title compared without case, accents or punctuation. */
    fun normalizedTitle(title: String): String =
        Normalizer
            .normalize(title, Normalizer.Form.NFD)
            .replace(marks, "")
            .lowercase(Locale.ROOT)
            .replace(separators, " ")
            .trim()

    /** The display name of an item: the archive name without its extension, or the folder name. */
    fun itemName(
        path: String,
        kind: ImportItemKind,
    ): String {
        val last = path.substringAfterLast('/')
        return if (kind == ImportItemKind.ARCHIVE) last.replace(archiveExtension, "") else last
    }

    /**
     * The work title and chapter name of an item laid out like Mihon downloads,
     * `<Source (LANG)>/<Title>/<[scanlator_]chapter>`, or null for any other layout.
     */
    fun mihonLayout(
        path: String,
        kind: ImportItemKind,
    ): Pair<String, String>? {
        val segments = path.split('/')
        if (segments.size < 3 || !mihonSource.matches(segments[segments.size - 3])) return null
        val title = segments[segments.size - 2].trim().takeIf { it.isNotEmpty() } ?: return null
        val chapter = itemName(path, kind)
        val scanlator = chapter.indexOf('_')
        val name = if (scanlator > 0 && chapter.substring(scanlator + 1).any(Char::isDigit)) chapter.substring(scanlator + 1) else chapter
        return title to name.trim()
    }

    /**
     * The canonical number of [item] once its work is titled [title]: the manifest number, else the
     * `ComicInfo.xml` number, else the number recognized from the chapter name without the title.
     */
    fun number(
        item: ChapterImportItem,
        title: String?,
    ): ChapterNumber? {
        val detection = item.detection
        ChapterNumber.parseCanonical(detection.identity?.number)?.let { return it }
        detection.comicNumber?.takeIf { it.isNotBlank() }?.let { raw ->
            (ChapterNumber.ofSource(raw) ?: ChapterNumber.recognize(null, raw, title))?.let { return it }
        }
        return ChapterNumber.recognize(null, detection.chapterName, title)
    }

    /**
     * The chapter of [entry]'s durable list with [number]: a current chapter before a superseded one,
     * one still listed by the source before one that is not.
     */
    fun matchChapter(
        entry: LibraryEntry,
        number: ChapterNumber?,
    ): LibraryChapter? {
        if (number == null) return null
        return entry.chapters
            .filter { ChapterNumber.of(it.chapter) == number }
            .sortedWith(compareBy<LibraryChapter> { it.superseded }.thenBy { !it.availableAtSource })
            .firstOrNull()
    }

    /**
     * The version of [chapterId] the work lists now: the chapter itself, or, when a repost replaced
     * it, the chapter that replaced it (following every later repost). Null when the work never listed it.
     */
    fun currentVersion(
        entry: LibraryEntry,
        chapterId: String,
    ): LibraryChapter? {
        var chapter = entry.chapter(chapterId) ?: return null
        val seen = mutableSetOf(chapter.id)
        while (true) {
            val next = chapter.supersededBy?.let(entry::chapter) ?: return chapter
            if (!seen.add(next.id)) return chapter
            chapter = next
        }
    }

    /**
     * The chapter of [entry] a platform manifest naming [identity] is imported into: the current
     * version of the manifest's chapter key when the work has that key (a manifest of this
     * installation), else the version the work lists now of the manifest's chapter ID, following
     * reposts. Null when neither is in the work's list, as for another installation's chapter the
     * work never listed.
     */
    fun manifestChapter(
        entry: LibraryEntry,
        identity: ImportedChapterIdentity,
    ): LibraryChapter? =
        identity.key?.let { ChapterKeys(entry.chapters).current(it) }
            ?: currentVersion(entry, identity.chapterId)

    /** The work suggested for [item] among [entries], with the layer it came from, when exactly one title matches. */
    fun suggestWork(
        item: ChapterImportItem,
        entries: List<LibraryEntry>,
    ): Pair<String, SuggestionLayer>? {
        val candidates =
            listOfNotNull(
                item.detection.comicSeries?.let { it to SuggestionLayer.COMIC_INFO },
                item.detection.folderTitle?.let { it to SuggestionLayer.MIHON },
            )
        for ((title, layer) in candidates) {
            val wanted = normalizedTitle(title)
            if (wanted.isEmpty()) continue
            val matches = entries.filter { normalizedTitle(it.snapshot.details.manga.title) == wanted }
            if (matches.size == 1) return matches.single().libraryId to layer
        }
        return null
    }

    /** The layer whose data the item's suggestions come from, or null when there is nothing to suggest. */
    fun layer(item: ChapterImportItem): SuggestionLayer? {
        val detection = item.detection
        return when {
            detection.identity != null -> SuggestionLayer.MANIFEST
            detection.comicSeries != null || detection.comicNumber != null -> SuggestionLayer.COMIC_INFO
            detection.folderTitle != null -> SuggestionLayer.MIHON
            ChapterNumber.recognize(null, detection.chapterName) != null -> SuggestionLayer.NAME
            else -> null
        }
    }

    /**
     * [item] assigned to [entry] by the user: its chapter is matched by the number recognized with the
     * work title, or left empty when no chapter of the list has it. A chapter the user picked for the
     * same work is kept.
     */
    fun assignWork(
        item: ChapterImportItem,
        entry: LibraryEntry,
    ): ChapterImportItem {
        val current = item.assignment
        if (current?.libraryId == entry.libraryId &&
            current.chapterChosen
        ) {
            return item.copy(assignment = current.copy(origin = AssignmentOrigin.USER))
        }
        val chapter = matchChapter(entry, number(item, entry.snapshot.details.manga.title))
        return item.copy(assignment = ImportAssignment(entry.libraryId, chapter?.id, AssignmentOrigin.USER))
    }

    /** [item] with the chapter the user picked from [entry]'s list; the choice survives later changes. */
    fun chooseChapter(
        item: ChapterImportItem,
        entry: LibraryEntry,
        chapterId: String,
    ): ChapterImportItem {
        require(entry.chapter(chapterId) != null) { "The chapter is not in the work's list" }
        return item.copy(assignment = ImportAssignment(entry.libraryId, chapterId, AssignmentOrigin.USER, chapterChosen = true))
    }

    /** The marked items that point at the same chapter as another marked item. */
    fun conflicts(items: List<ChapterImportItem>): Set<String> =
        items
            .filter { it.marked && it.assigned }
            .groupBy { checkNotNull(it.assignment).libraryId to it.assignment.chapterId }
            .values
            .filter { it.size > 1 }
            .flatten()
            .mapTo(linkedSetOf()) { it.id }

    /** What keeps the review from being confirmed; empty when it can be. */
    fun blockers(items: List<ChapterImportItem>): Set<Blocker> {
        val marked = items.filter { it.marked }
        return buildSet {
            if (marked.isEmpty()) add(Blocker.NOTHING_MARKED)
            if (marked.any { !it.assigned }) add(Blocker.PENDING_ITEMS)
            if (conflicts(items).isNotEmpty()) add(Blocker.CONFLICTS)
        }
    }
}
