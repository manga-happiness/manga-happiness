package app.mangahappiness.application.models

data class RepositoryIndexDocument(
    val catalog: RepositoryCatalog,
    val json: String,
)
