package app.mangahappiness.application.models

import app.mangahappiness.domain.models.catalog.Manga

data class MigrationChoice(
    val id: String,
    val manga: Manga,
    val sourceId: String,
    val sourceRevision: String,
)
