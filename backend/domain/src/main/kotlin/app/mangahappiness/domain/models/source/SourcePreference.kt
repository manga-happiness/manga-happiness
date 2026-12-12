package app.mangahappiness.domain.models.source

data class SourcePreference(
    val id: String,
    val label: String,
    val type: String,
    val defaultValue: Any?,
    val description: String? = null,
    val choices: List<Choice> = emptyList(),
)
