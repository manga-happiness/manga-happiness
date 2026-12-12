package app.mangahappiness.domain.models.progress

/** A change requested on one chapter's progress. */
sealed interface ProgressChange {
    /** The reader displayed [position]; it never turns a read chapter back to reading. */
    data class Position(
        val position: ReadingPosition,
    ) : ProgressChange

    /** The reader reached the end of the chapter while displaying it. */
    data object Complete : ProgressChange

    /** A manual mark, or a mark imported from a tracker; marking unread clears the position. */
    data class Mark(
        val read: Boolean,
    ) : ProgressChange
}
