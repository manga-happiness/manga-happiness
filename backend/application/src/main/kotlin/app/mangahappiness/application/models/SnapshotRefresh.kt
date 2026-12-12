package app.mangahappiness.application.models

import app.mangahappiness.domain.models.library.ChapterDiscovery

/** Whether a refreshed snapshot was stored for a library work, and the new chapters it brought. */
data class SnapshotRefresh(
    val published: Boolean,
    val discovery: ChapterDiscovery? = null,
)
