package app.mangahappiness.application.models

import app.mangahappiness.domain.models.progress.ChapterStatus

data class LibraryFilters(
    val statuses: Set<ChapterStatus>? = null,
    val sort: PersonalLibrarySort? = null,
    val hideNsfw: Boolean? = null,
    val serverCategoryIds: Set<String>? = null,
    val personalCategoryIds: Set<String>? = null,
) {
    fun updatedBy(changes: LibraryFilters): LibraryFilters =
        LibraryFilters(
            changes.statuses ?: statuses,
            changes.sort ?: sort,
            changes.hideNsfw ?: hideNsfw,
            changes.serverCategoryIds ?: serverCategoryIds,
            changes.personalCategoryIds ?: personalCategoryIds,
        )
}
