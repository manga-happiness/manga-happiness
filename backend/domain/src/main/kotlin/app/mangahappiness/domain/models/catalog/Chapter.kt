package app.mangahappiness.domain.models.catalog

import app.mangahappiness.domain.models.source.SourceReference

/**
 * A chapter as listed by its source. [number] is the spelling informed by the source and is the
 * one displayed. [canonicalNumber] is the interpretation recognized with the work title, when it
 * was computed; it is derived data, so it takes no part in equality and [copy] drops it. Without
 * it, [ChapterNumber.of] recognizes the number without the title. [commentsUrl] is the public
 * address of the chapter's discussion on the source site and [thumbnailUrl] the public address of its
 * thumbnail, both validated where they enter and leave.
 */
data class Chapter(
    val reference: SourceReference,
    val mangaId: String,
    val name: String,
    val number: String? = null,
    val uploadedAt: String? = null,
    val commentsUrl: String? = null,
    val thumbnailUrl: String? = null,
) {
    var canonicalNumber: ChapterNumber? = null
        private set

    /** This chapter carrying [value] as its canonical number. */
    fun withCanonicalNumber(value: ChapterNumber?): Chapter = copy().also { it.canonicalNumber = value }
}
