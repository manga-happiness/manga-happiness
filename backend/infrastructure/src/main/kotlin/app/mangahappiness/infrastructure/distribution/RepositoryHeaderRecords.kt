package app.mangahappiness.infrastructure.distribution

import app.mangahappiness.application.RepositoryHeader

/** Encrypted repository headers in business SQLite. */
interface RepositoryHeaderRecords {
    fun headers(url: String): List<RepositoryHeader>

    fun replace(
        url: String,
        headers: List<RepositoryHeader>,
    )
}
