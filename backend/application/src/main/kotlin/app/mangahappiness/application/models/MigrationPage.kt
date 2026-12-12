package app.mangahappiness.application.models

data class MigrationPage(
    val choices: List<MigrationChoice>,
    val page: Int,
    val hasNextPage: Boolean,
)
