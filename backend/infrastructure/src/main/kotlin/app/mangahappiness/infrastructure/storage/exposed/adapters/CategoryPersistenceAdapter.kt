package app.mangahappiness.infrastructure.storage.exposed.adapters

import app.mangahappiness.application.AutomationFailure
import app.mangahappiness.application.stores.CategoryStore
import app.mangahappiness.domain.models.library.Category
import app.mangahappiness.domain.models.library.CategoryRule
import app.mangahappiness.infrastructure.storage.exposed.BusinessDatabase
import app.mangahappiness.infrastructure.storage.exposed.tables.ServerCategoriesTable
import app.mangahappiness.infrastructure.storage.exposed.tables.ServerCategoryRulesTable
import app.mangahappiness.infrastructure.storage.exposed.tables.ServerDefaultCategoriesTable
import app.mangahappiness.infrastructure.storage.exposed.tables.ServerLibraryEntryCategoriesTable
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.SortOrder
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.inList
import org.jetbrains.exposed.v1.jdbc.batchInsert
import org.jetbrains.exposed.v1.jdbc.deleteAll
import org.jetbrains.exposed.v1.jdbc.deleteWhere
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.update
import java.util.UUID

internal class CategoryPersistenceAdapter(
    private val db: BusinessDatabase,
    private val now: () -> Long = System::currentTimeMillis,
    private val newId: () -> String = { "cat-" + UUID.randomUUID() },
) : CategoryStore {
    override fun categories(): List<Category> =
        db.read { ServerCategoriesTable.selectAll().orderBy(ServerCategoriesTable.id to SortOrder.ASC).map(::domain) }

    override fun category(id: String): Category? = db.read { byCategoryId(id)?.let(::domain) }

    override fun create(name: String): Category =
        db.write {
            val key = Category.key(name)
            if (byNameKey(key) != null) throw AutomationFailure(AutomationFailure.CATEGORY_NAME_TAKEN)
            val id = newId()
            ServerCategoriesTable.insert {
                it[categoryId] = id
                it[ServerCategoriesTable.name] = name
                it[nameKey] = key
                it[createdAt] = now()
            }
            Category(id, name)
        }

    override fun rename(
        id: String,
        name: String,
    ): Category =
        db.write {
            val row = byCategoryId(id) ?: throw AutomationFailure(AutomationFailure.CATEGORY_NOT_FOUND)
            val key = Category.key(name)
            val holder = byNameKey(key)
            if (holder != null && holder[ServerCategoriesTable.categoryId] != id) {
                throw AutomationFailure(AutomationFailure.CATEGORY_NAME_TAKEN)
            }
            ServerCategoriesTable.update({ ServerCategoriesTable.id eq row[ServerCategoriesTable.id] }) {
                it[ServerCategoriesTable.name] = name
                it[nameKey] = key
            }
            Category(row[ServerCategoriesTable.categoryId], name)
        }

    override fun remove(id: String) =
        db.write {
            val row = byCategoryId(id) ?: return@write
            ServerLibraryEntryCategoriesTable.deleteWhere { ServerLibraryEntryCategoriesTable.categoryId eq id }
            ServerCategoryRulesTable.deleteWhere { ServerCategoryRulesTable.categoryId eq id }
            ServerDefaultCategoriesTable.deleteWhere { ServerDefaultCategoriesTable.categoryId eq id }
            ServerCategoriesTable.deleteWhere { ServerCategoriesTable.id eq row[ServerCategoriesTable.id] }
            Unit
        }

    override fun memberships(): Map<String, Set<String>> =
        db.read {
            ServerLibraryEntryCategoriesTable
                .selectAll()
                .orderBy(ServerLibraryEntryCategoriesTable.id to SortOrder.ASC)
                .groupBy({ it[ServerLibraryEntryCategoriesTable.libraryId] }, { it[ServerLibraryEntryCategoriesTable.categoryId] })
                .mapValues { it.value.toSet() }
        }

    override fun categoriesOf(libraryId: String): Set<String> =
        db.read {
            ServerLibraryEntryCategoriesTable
                .selectAll()
                .where { ServerLibraryEntryCategoriesTable.libraryId eq libraryId }
                .mapTo(mutableSetOf()) { it[ServerLibraryEntryCategoriesTable.categoryId] }
        }

    override fun assign(
        libraryId: String,
        categoryIds: Set<String>,
    ): Set<String> =
        db.write {
            requireKnown(categoryIds)
            ServerLibraryEntryCategoriesTable.deleteWhere { ServerLibraryEntryCategoriesTable.libraryId eq libraryId }
            ServerLibraryEntryCategoriesTable.batchInsert(categoryIds.sorted(), shouldReturnGeneratedValues = false) { categoryId ->
                this[ServerLibraryEntryCategoriesTable.libraryId] = libraryId
                this[ServerLibraryEntryCategoriesTable.categoryId] = categoryId
            }
            categoryIds
        }

    override fun defaults(): Set<String> = db.read { loadDefaults() }

    override fun saveDefaults(categoryIds: Set<String>): Set<String> =
        db.write {
            requireKnown(categoryIds)
            ServerDefaultCategoriesTable.deleteAll()
            ServerDefaultCategoriesTable.batchInsert(categoryIds.sorted(), shouldReturnGeneratedValues = false) { categoryId ->
                this[ServerDefaultCategoriesTable.categoryId] = categoryId
            }
            loadDefaults()
        }

    override fun rule(key: String): CategoryRule = db.read { loadRule(key) }

    override fun saveRule(
        key: String,
        rule: CategoryRule,
    ): CategoryRule =
        db.write {
            requireKnown(rule.include + rule.exclude)
            ServerCategoryRulesTable.deleteWhere { ruleKey eq key }
            val rows =
                rule.include.sorted().map { INCLUDE to it } +
                    rule.exclude.sorted().map { EXCLUDE to it } +
                    listOfNotNull(
                        (INCLUDE to null).takeIf { rule.includeUncategorized },
                        (EXCLUDE to null).takeIf { rule.excludeUncategorized },
                    )
            ServerCategoryRulesTable.batchInsert(rows, shouldReturnGeneratedValues = false) { (mode, categoryId) ->
                this[ServerCategoryRulesTable.ruleKey] = key
                this[ServerCategoryRulesTable.mode] = mode
                this[ServerCategoryRulesTable.categoryId] = categoryId
            }
            loadRule(key)
        }

    override fun removeRule(key: String) =
        db.write {
            ServerCategoryRulesTable.deleteWhere { ruleKey eq key }
            Unit
        }

    private fun loadDefaults(): Set<String> =
        ServerDefaultCategoriesTable.selectAll().mapTo(mutableSetOf()) { it[ServerDefaultCategoriesTable.categoryId] }

    private fun loadRule(key: String): CategoryRule {
        val rows =
            ServerCategoryRulesTable
                .selectAll()
                .where { ServerCategoryRulesTable.ruleKey eq key }
                .map { it[ServerCategoryRulesTable.mode] to it[ServerCategoryRulesTable.categoryId] }
        return CategoryRule(
            include = rows.filter { it.first == INCLUDE }.mapNotNullTo(mutableSetOf()) { it.second },
            exclude = rows.filter { it.first == EXCLUDE }.mapNotNullTo(mutableSetOf()) { it.second },
            includeUncategorized = rows.any { it.first == INCLUDE && it.second == null },
            excludeUncategorized = rows.any { it.first == EXCLUDE && it.second == null },
        )
    }

    private fun requireKnown(ids: Set<String>) {
        if (ids.isEmpty()) return
        if (ServerCategoriesTable.selectAll().where { ServerCategoriesTable.categoryId inList ids }.count() != ids.size.toLong()) {
            throw AutomationFailure(AutomationFailure.CATEGORY_NOT_FOUND)
        }
    }

    private fun byCategoryId(id: String): ResultRow? =
        ServerCategoriesTable.selectAll().where { ServerCategoriesTable.categoryId eq id }.singleOrNull()

    private fun byNameKey(key: String): ResultRow? =
        ServerCategoriesTable.selectAll().where { ServerCategoriesTable.nameKey eq key }.singleOrNull()

    private fun domain(row: ResultRow) = Category(row[ServerCategoriesTable.categoryId], row[ServerCategoriesTable.name])

    private companion object {
        const val INCLUDE = "INCLUDE"
        const val EXCLUDE = "EXCLUDE"
    }
}
