package app.mangahappiness.application.models

import java.time.LocalDate

/** A work of a personal library expected to release a chapter on [predictedDate]. */
data class UpcomingRelease(
    val libraryId: String,
    val sourceId: String,
    val title: String,
    val predictedDate: LocalDate,
    val coverUrl: String? = null,
)
