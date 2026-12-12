package app.mangahappiness.domain.models.source.repository

/** What started a refresh of every repository index. */
enum class RepositoryRefreshOrigin {
    SCHEDULED,
    MANUAL,
}
