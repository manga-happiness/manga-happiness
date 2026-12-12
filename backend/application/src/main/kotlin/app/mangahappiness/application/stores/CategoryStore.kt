package app.mangahappiness.application.stores

import app.mangahappiness.domain.models.library.Category
import app.mangahappiness.domain.models.library.CategoryRule

/** Categories, the categories of each library work and the category rule of each use. */
interface CategoryStore {
    fun categories(): List<Category>

    fun category(id: String): Category?

    /** Fails with `CATEGORY_NAME_TAKEN` when another category has the same name without case. */
    fun create(name: String): Category

    fun rename(
        id: String,
        name: String,
    ): Category

    /** Removes the category, its memberships, its mentions in every rule and its default, in one transaction. */
    fun remove(id: String)

    /** The category IDs of each library work that has any. */
    fun memberships(): Map<String, Set<String>>

    fun categoriesOf(libraryId: String): Set<String>

    /** Replaces the categories of a library work; unknown category IDs fail with `CATEGORY_NOT_FOUND`. */
    fun assign(
        libraryId: String,
        categoryIds: Set<String>,
    ): Set<String>

    /** The rule kept under [key] (a `CategoryUse` key), or the rule that admits every work. */
    fun rule(key: String): CategoryRule

    /** Unknown category IDs fail with `CATEGORY_NOT_FOUND`. */
    fun saveRule(
        key: String,
        rule: CategoryRule,
    ): CategoryRule

    fun removeRule(key: String)

    /** The default server categories, given to every work when it enters the library. */
    fun defaults(): Set<String>

    /** Replaces the default server categories; unknown category IDs fail with `CATEGORY_NOT_FOUND` and change nothing. */
    fun saveDefaults(categoryIds: Set<String>): Set<String>
}
