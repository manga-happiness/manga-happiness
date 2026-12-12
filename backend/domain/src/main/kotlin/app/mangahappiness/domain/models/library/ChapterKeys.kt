package app.mangahappiness.domain.models.library

import app.mangahappiness.domain.models.progress.ChapterIdentity

/**
 * The chapter keys of one work's durable list, indexed for resolving platform data. Each
 * key has its versions (a chain of reposts) and one current version: the version not superseded,
 * one still listed by the source first. A work outside the library has no keys ([NONE]); its data is
 * resolved by source identity alone.
 */
class ChapterKeys(
    chapters: List<LibraryChapter>,
) {
    private val keyed = chapters.filter { it.key != null }
    private val byIdentity: Map<ChapterIdentity, LibraryChapter> = keyed.associateBy { identity(it) }
    private val byKey: Map<String, List<LibraryChapter>> = keyed.groupBy { checkNotNull(it.key) }

    /** The key of the listed version with [identity], or null when no version has it. */
    fun keyOf(identity: ChapterIdentity): String? = byIdentity[identity]?.key

    /**
     * The key that data recorded with [recorded] and naming [identity] belongs to: its recorded key
     * when this list has it, else the key of the version with its identity. A key this list does not
     * have (from a previous membership of the work) counts as no key.
     */
    fun keyOf(
        recorded: String?,
        identity: ChapterIdentity,
    ): String? = recorded?.takeIf { it in byKey } ?: keyOf(identity)

    /** Every version of [key], in list order. */
    fun versions(key: String): List<LibraryChapter> = byKey[key].orEmpty()

    /** The current version of [key]. */
    fun current(key: String): LibraryChapter? {
        val versions = versions(key)
        return versions.firstOrNull { !it.superseded && it.availableAtSource }
            ?: versions.firstOrNull { !it.superseded }
            ?: versions.firstOrNull()
    }

    /** Whether [identity] names the current version of its key; true for a chapter without a key. */
    fun isCurrent(identity: ChapterIdentity): Boolean {
        val key = keyOf(identity) ?: return true
        return current(key)?.let(::identity) == identity
    }

    companion object {
        val NONE = ChapterKeys(emptyList())

        private fun identity(chapter: LibraryChapter) =
            ChapterIdentity(chapter.chapter.reference.sourceId, chapter.chapter.mangaId, chapter.id)
    }
}
