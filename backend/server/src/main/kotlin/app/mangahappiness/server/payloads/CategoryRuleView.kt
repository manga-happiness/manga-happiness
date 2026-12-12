package app.mangahappiness.server.payloads

import app.mangahappiness.domain.models.library.CategoryRule
import app.mangahappiness.domain.models.progress.ChapterProgress
import app.mangahappiness.domain.models.progress.ReadingPosition
import kotlinx.serialization.Serializable

/** A category rule on the wire: `UNCATEGORIZED` in a list stands for works without categories. */
@Serializable
data class CategoryRuleView(
    val include: List<String> = emptyList(),
    val exclude: List<String> = emptyList(),
) {
    fun rule(): CategoryRule =
        CategoryRule(
            include = include.filterNot { it == UNCATEGORIZED }.toSet(),
            exclude = exclude.filterNot { it == UNCATEGORIZED }.toSet(),
            includeUncategorized = UNCATEGORIZED in include,
            excludeUncategorized = UNCATEGORIZED in exclude,
        )

    companion object {
        const val UNCATEGORIZED = "UNCATEGORIZED"

        fun of(value: CategoryRule) =
            CategoryRuleView(
                value.include.sorted() + listOfNotNull(UNCATEGORIZED.takeIf { value.includeUncategorized }),
                value.exclude.sorted() + listOfNotNull(UNCATEGORIZED.takeIf { value.excludeUncategorized }),
            )
    }
}
