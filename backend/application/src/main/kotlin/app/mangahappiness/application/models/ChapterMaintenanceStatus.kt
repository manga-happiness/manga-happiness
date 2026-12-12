package app.mangahappiness.application.models

import app.mangahappiness.domain.models.maintenance.ChapterMaintenanceRun

/**
 * A maintenance run as the administration shows it: the stored [run] and, only while it is the run
 * being processed, the chapter in progress ([progress], kept in memory).
 */
data class ChapterMaintenanceStatus(
    val run: ChapterMaintenanceRun,
    val progress: ChapterMaintenanceProgress?,
)
