package app.mangahappiness.application.models

import app.mangahappiness.domain.models.catalog.MangaIdentity

data class StatusLookup(
    val work: MangaIdentity?,
    val libraryId: String?,
    val chapterId: String?,
)
