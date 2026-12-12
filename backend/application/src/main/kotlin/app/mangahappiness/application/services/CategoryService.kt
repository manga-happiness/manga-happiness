package app.mangahappiness.application.services

import app.mangahappiness.application.AutomationFailure
import app.mangahappiness.application.repositories.LibraryRepository
import app.mangahappiness.application.stores.CategoryStore
import app.mangahappiness.domain.models.library.Category
import app.mangahappiness.domain.models.library.CategoryRule

/** Categories of library works and the category rules of each use. */
class CategoryService(
    private val store: CategoryStore,
    private val library: LibraryRepository,
) {
    fun categories(): List<Category> = store.categories().sortedBy { it.key }

    fun create(name: String): Category = store.create(Category.name(name))

    fun rename(
        id: String,
        name: String,
    ): Category = store.rename(id, Category.name(name))

    fun remove(id: String) {
        store.category(id) ?: throw AutomationFailure(AutomationFailure.CATEGORY_NOT_FOUND)
        store.remove(id)
    }

    fun memberships(): Map<String, Set<String>> = store.memberships()

    fun categoriesOf(libraryId: String): Set<String> = store.categoriesOf(libraryId)

    fun assign(
        libraryId: String,
        categoryIds: Set<String>,
    ): Set<String> {
        library.entryById(libraryId) ?: throw AutomationFailure(AutomationFailure.LIBRARY_NOT_FOUND)
        return store.assign(libraryId, categoryIds)
    }

    fun defaults(): Set<String> = store.defaults()

    fun saveDefaults(categoryIds: Set<String>): Set<String> = store.saveDefaults(categoryIds)

    fun rule(key: String): CategoryRule = store.rule(key)

    fun saveRule(
        key: String,
        rule: CategoryRule,
    ): CategoryRule = store.saveRule(key, rule)

    /** Whether the library work [libraryId] is inside the rule kept under [key]. */
    fun admits(
        key: String,
        libraryId: String,
    ): Boolean = store.rule(key).admits(store.categoriesOf(libraryId))
}
