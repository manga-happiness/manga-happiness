package app.mangahappiness.application.models

import app.mangahappiness.domain.models.maintenance.ChapterMaintenanceKind

/**
 * The maintenance runs of each kind: the active run of that kind, or else its latest finished one;
 * null for a kind that never ran.
 */
data class ChapterMaintenanceOverview(
    val imageFormat: ChapterMaintenanceStatus?,
    val container: ChapterMaintenanceStatus?,
) {
    /** The run of [kind]. */
    fun of(kind: ChapterMaintenanceKind): ChapterMaintenanceStatus? =
        when (kind) {
            ChapterMaintenanceKind.IMAGE_FORMAT -> imageFormat
            ChapterMaintenanceKind.CONTAINER -> container
        }
}
