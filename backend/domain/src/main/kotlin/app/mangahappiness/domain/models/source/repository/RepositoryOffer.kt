package app.mangahappiness.domain.models.source.repository

import app.mangahappiness.domain.models.source.AvailableSource

data class RepositoryOffer(
    val id: String,
    val repositoryId: String,
    val catalogRevision: Long,
    val obtainedAt: Long,
    val source: AvailableSource,
)
