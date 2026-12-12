package app.mangahappiness.application

data class RepositoryAuthentication(
    val status: String,
    val headerNames: List<String> = emptyList(),
)
