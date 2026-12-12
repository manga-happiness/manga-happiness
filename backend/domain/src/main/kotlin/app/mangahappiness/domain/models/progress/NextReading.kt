package app.mangahappiness.domain.models.progress

import app.mangahappiness.domain.models.catalog.Chapter

/** The action shown before a work's chapter list. */
sealed interface NextReading {
    /** No progress yet: the first readable chapter in reading order. */
    data class Start(
        val chapter: Chapter,
    ) : NextReading

    /** The partial chapter to resume at [position], or the first readable chapter not read. */
    data class Continue(
        val chapter: Chapter,
        val position: ReadingPosition?,
    ) : NextReading

    /** Every listed chapter is read. */
    data object UpToDate : NextReading

    /** Nothing pending can be read now. */
    data object Unavailable : NextReading
}
