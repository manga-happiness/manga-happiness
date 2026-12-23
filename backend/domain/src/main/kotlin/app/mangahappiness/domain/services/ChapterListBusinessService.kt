/*
 * Repost recognition adapted from Komikku's SyncChaptersWithSource
 * (https://github.com/komikku-app/komikku/blob/290267dd4c99f5b46812240fb0e4bc6b3ee8c562/app/src/main/java/eu/kanade/domain/chapter/interactor/SyncChaptersWithSource.kt),
 * Copyright Komikku and Tachiyomi contributors, Apache License 2.0
 * (LICENSES/Komikku-Apache-2.0.txt).
 *
 * Modified for Manga Happiness: chapters that disappear are kept as unavailable instead of being
 * deleted, chapters are identified by their opaque source ID instead of their URL, reposts are
 * paired one to one by canonical number in source order, the replaced chapter keeps a link to
 * its replacement and both share the platform chapter key and release date. Read state follows that
 * key; there are no bookmarks.
 */
package app.mangahappiness.domain.services

import app.mangahappiness.domain.models.catalog.Chapter
import app.mangahappiness.domain.models.catalog.ChapterNumber
import app.mangahappiness.domain.models.library.ChapterListMerge
import app.mangahappiness.domain.models.library.LibraryChapter
import app.mangahappiness.domain.models.source.SourceReference
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.UUID

/** Compares a work's durable chapter list with a new list from its source. */
object ChapterListBusinessService {
    /**
     * Merges [incoming] (source order, newest first) into [previous] at [now]. With [baseline],
     * new chapters form the starting list and nothing counts as discovered. Chapters keep their
     * canonical number recognized with the work [title].
     *
     * Chapter keys: a chapter already listed keeps its key, a repost takes the key of the chapter it
     * replaced and a new chapter draws one from [newKey]. A replaced version listed again while a
     * later version of its chain is still listed becomes a chapter of its own with a new key; what
     * was recorded under the old key stays with the chain.
     *
     * Release dates: a chapter already listed keeps its date, a repost takes the date of the chapter
     * it replaced and a new chapter takes the date its source informed, else the day of [now], both
     * in [zone].
     *
     * Local chapters: a local chapter that no repost replaced merges into the chapter that appeared
     * with its canonical number, in a baseline too. That chapter takes its key, so the imported
     * download and every user's read state follow it, keeps its own dates and is not discovered; the
     * local chapter stays replaced by it. Local chapters are never vanished or listed again.
     */
    fun merge(
        previous: List<LibraryChapter>,
        incoming: List<Chapter>,
        title: String,
        now: Long,
        baseline: Boolean = false,
        newKey: () -> String = ::randomKey,
        zone: ZoneId = ZoneOffset.UTC,
    ): ChapterListMerge {
        val prior = withKeys(previous, newKey)
        val known = prior.associateBy { it.id }
        val listed = incoming.distinctBy { it.reference.id }.map { canonical(it, title) }
        val listedIds = listed.mapTo(mutableSetOf()) { it.reference.id }

        val appeared = listed.filter { it.reference.id !in known }
        val vanished = prior.filter { it.availableAtSource && it.id !in listedIds }
        val reappeared = prior.filter { !it.availableAtSource && it.id in listedIds }.map { it.id }
        val reposts =
            (if (baseline) emptyMap() else pairReposts(vanished, appeared)).let { paired ->
                // A local chapter merges into the source chapter of its number, in a baseline too.
                val locals = prior.filter { it.local && !it.superseded }
                paired + pairReposts(locals, appeared.filter { it.reference.id !in paired.values })
            }
        val replacedBy = reposts.entries.associate { (old, new) -> new to known.getValue(old) }

        val current =
            listed.map { chapter ->
                val before = known[chapter.reference.id]
                val replacing = replacedBy[chapter.reference.id]
                // A local chapter hands over only its key: its dates were never the source's.
                val replaced = replacing?.takeUnless { it.local }
                LibraryChapter(
                    chapter,
                    firstSeenAt = before?.firstSeenAt ?: replaced?.firstSeenAt ?: now,
                    lastSeenAt = now,
                    availableAtSource = true,
                    supersededBy = null,
                    key =
                        when {
                            before != null && laterVersionListed(before, known, listedIds) -> newKey()
                            before != null -> before.key
                            replacing != null -> replacing.key
                            else -> newKey()
                        },
                    releaseDate =
                        before?.let { ChapterReleaseBusinessService.of(it, zone) }
                            ?: replaced?.let { ChapterReleaseBusinessService.of(it, zone) }
                            ?: ChapterReleaseBusinessService.releaseDate(chapter.uploadedAt, now, zone),
                )
            }
        val kept =
            prior
                .filter { it.id !in listedIds }
                .map { old ->
                    old.copy(
                        availableAtSource = false,
                        supersededBy = reposts[old.id] ?: old.supersededBy,
                        releaseDate = ChapterReleaseBusinessService.of(old, zone),
                    )
                }
        val discovered = if (baseline) emptyList() else appeared.filter { it.reference.id !in replacedBy }
        return ChapterListMerge(
            ordered(prior, current, kept),
            discovered,
            reposts,
            vanished.map { it.id },
            reappeared,
        )
    }

    /**
     * [chapters] with a key for every chapter stored without one, as by an older server: a superseded
     * version takes the key at the end of its chain, any other chapter a new key from [newKey].
     */
    fun withKeys(
        chapters: List<LibraryChapter>,
        newKey: () -> String = ::randomKey,
    ): List<LibraryChapter> {
        if (chapters.all { it.key != null }) return chapters
        val byId = chapters.associateBy { it.id }
        val keys = mutableMapOf<String, String>()

        fun keyOf(chapter: LibraryChapter): String {
            chapter.key?.let { return it }
            keys[chapter.id]?.let { return it }
            val seen = mutableSetOf(chapter.id)
            var end = chapter
            while (end.key == null) {
                val next = end.supersededBy?.let(byId::get) ?: break
                if (!seen.add(next.id)) break
                end = next
            }
            val key = end.key ?: keys[end.id] ?: newKey()
            seen.forEach { keys[it] = key }
            return key
        }
        return chapters.map { if (it.key != null) it else it.copy(key = keyOf(it)) }
    }

    /**
     * [next], the first list of the source a work migrated to, with the keys of the chapters of
     * [previous] with the same canonical number, so downloads, read state and public ids stay with their
     * chapter. Of several versions of a number, the latest in [next] takes the key; in [previous] it is
     * the one of a version in [downloaded], else of the latest. A number that already took the key of a
     * local chapter keeps it, and chapters without a number, or new to the work, keep their own.
     */
    fun inheritingKeys(
        previous: List<LibraryChapter>,
        next: List<LibraryChapter>,
        downloaded: Set<String>,
    ): List<LibraryChapter> {
        val before = previous.filter { !it.superseded && it.key != null }
        val latest = DownloadedChapterBusinessService.numbered(before)
        val read = before.filter { it.key in downloaded }.mapNotNull { chapter -> number(chapter)?.let { it to checkNotNull(chapter.key) } }
        val inherited = latest + read
        val targets = DownloadedChapterBusinessService.numbered(next.filterNot { it.local })
        val used = next.mapNotNull { it.key }.filter { it in inherited.values }.toSet()
        val given = targets.mapNotNull { (number, own) -> inherited[number]?.takeIf { it !in used }?.let { own to it } }.toMap()
        return next.map { chapter -> given[chapter.key]?.let { chapter.copy(key = it) } ?: chapter }
    }

    private fun number(chapter: LibraryChapter): String? = ChapterNumber.of(chapter.chapter)?.text

    /** A new opaque chapter key. */
    fun randomKey(): String = UUID.randomUUID().toString()

    /**
     * The local chapters of [chapters] kept when their work is bound to the source work [manga], as
     * a migration does: each one names that source work, keeps its key (so its imported download
     * stays with it) and is no longer replaced, so the new source's list merges it again by number.
     */
    fun keptLocals(
        chapters: List<LibraryChapter>,
        manga: SourceReference,
    ): List<LibraryChapter> =
        chapters.filter { it.local }.map { local ->
            val chapter = local.chapter
            local.copy(
                chapter =
                    chapter
                        .copy(reference = chapter.reference.copy(sourceId = manga.sourceId), mangaId = manga.id)
                        .withCanonicalNumber(chapter.canonicalNumber),
                supersededBy = null,
            )
        }

    /** The canonical number of [chapter] recognized with the work [title]. */
    fun canonical(
        chapter: Chapter,
        title: String,
    ): Chapter = chapter.withCanonicalNumber(ChapterNumber.recognize(chapter.number, chapter.name, title))

    /** Whether a later version of the chain [chapter] was replaced into is still [listed]. */
    private fun laterVersionListed(
        chapter: LibraryChapter,
        known: Map<String, LibraryChapter>,
        listed: Set<String>,
    ): Boolean {
        val seen = mutableSetOf(chapter.id)
        var next = chapter.supersededBy
        while (next != null && seen.add(next)) {
            if (next in listed) return true
            next = known[next]?.supersededBy
        }
        return false
    }

    /**
     * Each vanished chapter is replaced by a chapter that appeared with the same canonical number,
     * one to one, both sides in source order. Chapters without a number are never paired.
     */
    private fun pairReposts(
        vanished: List<LibraryChapter>,
        appeared: List<Chapter>,
    ): Map<String, String> {
        val candidates =
            appeared
                .filter { it.canonicalNumber != null }
                .groupBy { checkNotNull(it.canonicalNumber) }
                .mapValues { it.value.toMutableList() }
        val pairs = linkedMapOf<String, String>()
        for (old in vanished) {
            val number = ChapterNumber.of(old.chapter) ?: continue
            val replacement = candidates[number]?.removeFirstOrNull() ?: continue
            pairs[old.id] = replacement.reference.id
        }
        return pairs
    }

    /**
     * The new list in source order, with every chapter no longer listed placed right after its
     * replacement, or else right after the chapter that preceded it in the previous list, or
     * first when none did.
     */
    private fun ordered(
        previous: List<LibraryChapter>,
        current: List<LibraryChapter>,
        kept: List<LibraryChapter>,
    ): List<LibraryChapter> {
        val result = current.toMutableList()
        val keptById = kept.associateBy { it.id }
        var anchor: String? = null
        for (old in previous) {
            val stale = keptById[old.id]
            if (stale == null) {
                anchor = old.id
                continue
            }
            val replacement = stale.supersededBy?.let { id -> result.indexOfFirst { it.id == id } }?.takeIf { it >= 0 }
            val at = replacement ?: anchor?.let { id -> result.indexOfFirst { it.id == id } } ?: -1
            result.add(at + 1, stale)
            anchor = old.id
        }
        return result
    }
}
