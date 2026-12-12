package app.mangahappiness.application.models

import app.mangahappiness.domain.models.source.AvailableSource

data class RepositoryCatalog(
    val name: String,
    val sources: List<AvailableSource>,
)
