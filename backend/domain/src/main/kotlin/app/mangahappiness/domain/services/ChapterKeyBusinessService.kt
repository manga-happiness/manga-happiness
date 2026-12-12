package app.mangahappiness.domain.services

import app.mangahappiness.domain.models.library.ChapterKeys
import app.mangahappiness.domain.models.library.LibraryChapter
import app.mangahappiness.domain.models.progress.ChapterIdentity

/**
 * Resolves the platform data of a chapter by its chapter key. In a library work, the data
 * of a chapter is the data with its key or, without a key, naming any version of it; elsewhere, the
 * data naming its source identity. Downloaded chapters keep their effective key
 * ([DownloadedChapterBusinessService]).
 */
object ChapterKeyBusinessService {
    /** The keys of a work's durable list; [ChapterKeys.NONE] for a work outside the library. */
    fun keys(chapters: List<LibraryChapter>?): ChapterKeys = if (chapters.isNullOrEmpty()) ChapterKeys.NONE else ChapterKeys(chapters)

    /**
     * The key the chapter with [identity] has in the work of [keys], for recording it with new
     * data; null outside the library or for a chapter the work never listed.
     */
    fun keyFor(
        keys: ChapterKeys,
        identity: ChapterIdentity,
    ): String? = keys.keyOf(identity)
}
