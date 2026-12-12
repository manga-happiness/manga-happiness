package app.mangahappiness.application.stores

import app.mangahappiness.application.RepositoryHeader

interface RepositoryHeaderStore {
    fun headers(url: String): List<RepositoryHeader>

    fun replace(
        url: String,
        headers: List<RepositoryHeader>,
    )
}
