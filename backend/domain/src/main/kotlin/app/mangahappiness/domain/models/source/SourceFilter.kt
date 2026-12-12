package app.mangahappiness.domain.models.source

data class SourceFilter(
    val id: String,
    val label: String,
    val type: String,
    val defaultValue: Any?,
    val choices: List<Choice>,
    val dynamic: Boolean,
)
