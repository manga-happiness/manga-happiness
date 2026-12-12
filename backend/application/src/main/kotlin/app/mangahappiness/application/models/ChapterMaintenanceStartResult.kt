package app.mangahappiness.application.models

import app.mangahappiness.domain.models.maintenance.ChapterMaintenanceRun

/** What recording a new maintenance run did, decided in one transaction. */
sealed interface ChapterMaintenanceStartResult {
    /** The run and its chapters were recorded; finished runs of the same kind before it were deleted. */
    data class Started(
        val run: ChapterMaintenanceRun,
    ) : ChapterMaintenanceStartResult

    /** Another run, of any kind, is running or cancelling; nothing changed. */
    data class Busy(
        val run: ChapterMaintenanceRun,
    ) : ChapterMaintenanceStartResult

    /** Some chosen categories do not exist (any more); nothing changed. */
    data class UnknownCategories(
        val categoryIds: Set<String>,
    ) : ChapterMaintenanceStartResult
}
