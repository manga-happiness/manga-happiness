package app.mangahappiness.domain.models.library

import app.mangahappiness.domain.models.catalog.Chapter
import java.time.LocalDate

/**
 * A chapter a library work has ever listed. A chapter that disappears from the source is kept,
 * unavailable at the source; a chapter replaced by a repost names its replacement in
 * [supersededBy]. [firstSeenAt] is when the work first listed it (inherited by a repost).
 *
 * [key] is the platform chapter key: opaque, assigned when the chapter is first seen and
 * shared by every version of a chain of reposts, so the data of the platform stays with the chapter
 * when the source changes its ID. The source ID only names this version. Every stored chapter has a
 * key; it is null only in a list built in memory that was never stored.
 *
 * [releaseDate] is the calendar day the chapter came out: the date the source informed or, without
 * it, the day the work first listed the chapter. It is fixed when the chapter enters the list and
 * inherited by a repost; it is null only in a list built in memory from source data alone.
 */
data class LibraryChapter(
    val chapter: Chapter,
    val firstSeenAt: Long,
    val lastSeenAt: Long,
    val availableAtSource: Boolean = true,
    val supersededBy: String? = null,
    val key: String? = null,
    val releaseDate: LocalDate? = null,
) {
    val id: String get() = chapter.reference.id

    val superseded: Boolean get() = supersededBy != null
}
