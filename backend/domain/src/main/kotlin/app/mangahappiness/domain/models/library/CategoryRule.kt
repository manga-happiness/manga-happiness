package app.mangahappiness.domain.models.library

/**
 * Which library works a use of categories applies to. A work is out when it has an excluded
 * category (or none, with [excludeUncategorized]); otherwise it is in when the include list is
 * empty or names one of its categories (or, with [includeUncategorized], when it has none).
 */
data class CategoryRule(
    val include: Set<String> = emptySet(),
    val exclude: Set<String> = emptySet(),
    val includeUncategorized: Boolean = false,
    val excludeUncategorized: Boolean = false,
) {
    private val includesNothing: Boolean get() = include.isEmpty() && !includeUncategorized

    /** Whether a work with [categories] is inside this rule. */
    fun admits(categories: Set<String>): Boolean {
        val uncategorized = categories.isEmpty()
        if (uncategorized && excludeUncategorized) return false
        if (categories.any { it in exclude }) return false
        if (includesNothing) return true
        return (uncategorized && includeUncategorized) || categories.any { it in include }
    }

    /** The rule without [categoryId], as when the category is removed. */
    fun without(categoryId: String): CategoryRule = copy(include = include - categoryId, exclude = exclude - categoryId)

    companion object {
        val ALL = CategoryRule()
    }
}
