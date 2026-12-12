package app.mangahappiness.application

import app.mangahappiness.application.models.RepositoryIndexDocument

interface SourceRepositoryDistribution {
    fun normalizeIndexUrl(url: String): String

    fun validateHeaders(headers: List<RepositoryHeader>): List<RepositoryHeader>

    fun index(
        url: String,
        headers: List<RepositoryHeader>,
    ): RepositoryIndexDocument
}
