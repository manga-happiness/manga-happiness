package app.mangahappiness.infrastructure.storage.exposed.adapters

import app.mangahappiness.application.AccountFailure
import app.mangahappiness.application.AutomationFailure
import app.mangahappiness.application.models.LibraryCandidate
import app.mangahappiness.application.models.LibraryFilterScope
import app.mangahappiness.application.models.LibraryFilters
import app.mangahappiness.application.stores.PersonalLibraryStore
import app.mangahappiness.domain.models.library.Category
import app.mangahappiness.domain.models.library.LibraryEntry
import app.mangahappiness.infrastructure.storage.CatalogJson
import app.mangahappiness.infrastructure.storage.exposed.BusinessDatabase
import app.mangahappiness.infrastructure.storage.exposed.tables.ServerLibraryChaptersTable
import app.mangahappiness.infrastructure.storage.exposed.tables.ServerLibraryEntriesTable
import app.mangahappiness.infrastructure.storage.exposed.tables.UserCategoriesTable
import app.mangahappiness.infrastructure.storage.exposed.tables.UserDefaultCategoriesTable
import app.mangahappiness.infrastructure.storage.exposed.tables.UserLibraryEntriesTable
import app.mangahappiness.infrastructure.storage.exposed.tables.UserLibraryEntryCategoriesTable
import app.mangahappiness.infrastructure.storage.exposed.tables.UserLibraryPreferencesTable
import app.mangahappiness.infrastructure.storage.exposed.tables.UsersTable
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.SortOrder
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.inList
import org.jetbrains.exposed.v1.core.inSubQuery
import org.jetbrains.exposed.v1.core.isNull
import org.jetbrains.exposed.v1.core.notInSubQuery
import org.jetbrains.exposed.v1.jdbc.Query
import org.jetbrains.exposed.v1.jdbc.batchInsert
import org.jetbrains.exposed.v1.jdbc.deleteWhere
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.select
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.update
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.time.format.DateTimeParseException
import java.util.UUID

internal class PersonalLibraryPersistenceAdapter(
    private val db: BusinessDatabase,
) : PersonalLibraryStore {
    override fun works(owner: String): List<LibraryEntry> =
        db.read {
            val userId = ownerId(owner)
            val rows =
                ServerLibraryEntriesTable
                    .selectAll()
                    .where { ServerLibraryEntriesTable.libraryId inSubQuery personalLibraryIds(userId) }
                    .orderBy(ServerLibraryEntriesTable.addedAt to SortOrder.ASC, ServerLibraryEntriesTable.libraryId to SortOrder.ASC)
                    .toList()
            val titles = WorkTitleRecords.loadAll(rows.map { it[ServerLibraryEntriesTable.libraryId] })
            rows.map { libraryEntryOf(it, titles = titles[it[ServerLibraryEntriesTable.libraryId]].orEmpty()) }
        }

    override fun candidates(owner: String): List<LibraryCandidate> =
        db.read {
            val userId = ownerId(owner)
            libraryCandidates(ServerLibraryEntriesTable.libraryId inSubQuery personalLibraryIds(userId))
        }

    override fun latestReleases(
        owner: String,
        libraryIds: List<String>,
    ): Map<String, Instant> =
        db.read {
            val userId = ownerId(owner)
            val chapters = ServerLibraryChaptersTable
            buildMap {
                for (batch in libraryIds.chunked(500)) {
                    chapters
                        .select(chapters.libraryId, chapters.chapterJson)
                        .where {
                            (chapters.libraryId inList batch) and (chapters.libraryId inSubQuery personalLibraryIds(userId)) and
                                (chapters.availableAtSource eq 1) and chapters.supersededBy.isNull()
                        }.forEach { row ->
                            val id = row[chapters.libraryId]
                            val date = releaseDate(CatalogJson.chapter(row[chapters.chapterJson]).uploadedAt)
                            if (date != null && (get(id)?.let { date > it } != false)) put(id, date)
                        }
                }
            }
        }

    private fun releaseDate(value: String?): Instant? {
        if (value.isNullOrBlank()) return null
        return try {
            Instant.parse(value)
        } catch (_: DateTimeParseException) {
            try {
                LocalDate.parse(value).atStartOfDay().toInstant(ZoneOffset.UTC)
            } catch (_: DateTimeParseException) {
                null
            }
        }
    }

    override fun eligibleWorks(owner: String): List<LibraryCandidate> =
        db.read {
            val userId = ownerId(owner)
            libraryCandidates(ServerLibraryEntriesTable.libraryId notInSubQuery personalLibraryIds(userId))
        }

    override fun hasServerWorks(): Boolean = db.read { ServerLibraryEntriesTable.selectAll().count() != 0L }

    override fun affectedAccounts(libraryId: String): Long =
        db.read {
            if (!ServerLibraryEntriesTable.selectAll().where { ServerLibraryEntriesTable.libraryId eq libraryId }.any()) {
                throw AutomationFailure(AutomationFailure.LIBRARY_NOT_FOUND)
            }
            UserLibraryEntriesTable.selectAll().where { UserLibraryEntriesTable.libraryId eq libraryId }.count()
        }

    override fun memberships(owner: String): Map<String, Set<String>> =
        db.read {
            val userId = ownerId(owner)
            UserLibraryEntryCategoriesTable
                .selectAll()
                .where { UserLibraryEntryCategoriesTable.userId eq userId }
                .groupBy({ it[UserLibraryEntryCategoriesTable.libraryId] }, { it[UserLibraryEntryCategoriesTable.categoryId] })
                .mapValues { it.value.toSet() }
        }

    override fun contains(
        owner: String,
        libraryId: String,
    ): Boolean = db.read { holds(ownerId(owner), libraryId) }

    override fun add(
        owner: String,
        libraryIds: Set<String>,
    ) {
        if (libraryIds.isEmpty()) return
        db.write {
            val userId = ownerId(owner)
            for (batch in libraryIds.chunked(500)) {
                val known = ServerLibraryEntriesTable.selectAll().where { ServerLibraryEntriesTable.libraryId inList batch }.count()
                if (known != batch.size.toLong()) throw AutomationFailure(AutomationFailure.LIBRARY_NOT_FOUND)
            }
            PersonalLinkRecords.link(userId, libraryIds)
        }
    }

    override fun remove(
        owner: String,
        libraryId: String,
    ) = db.write {
        val userId = ownerId(owner)
        UserLibraryEntriesTable.deleteWhere {
            (UserLibraryEntriesTable.userId eq userId) and (UserLibraryEntriesTable.libraryId eq libraryId)
        }
        Unit
    }

    override fun categories(owner: String): List<Category> =
        db.read {
            val userId = ownerId(owner)
            UserCategoriesTable
                .selectAll()
                .where { UserCategoriesTable.userId eq userId }
                .map { Category(it[UserCategoriesTable.categoryId], it[UserCategoriesTable.name]) }
        }

    override fun createCategory(
        owner: String,
        name: String,
    ): Category =
        db.write {
            val userId = ownerId(owner)
            val key = Category.key(name)
            requireAvailableName(userId, key)
            val id = UUID.randomUUID().toString()
            UserCategoriesTable.insert {
                it[UserCategoriesTable.userId] = userId
                it[categoryId] = id
                it[UserCategoriesTable.name] = name
                it[nameKey] = key
            }
            Category(id, name)
        }

    override fun renameCategory(
        owner: String,
        id: String,
        name: String,
    ): Category =
        db.write {
            val userId = ownerId(owner)
            val row = ownedCategory(userId, id)
            val key = Category.key(name)
            requireAvailableName(userId, key, id)
            UserCategoriesTable.update({ UserCategoriesTable.id eq row[UserCategoriesTable.id] }) {
                it[UserCategoriesTable.name] = name
                it[nameKey] = key
            }
            Category(row[UserCategoriesTable.categoryId], name)
        }

    override fun removeCategory(
        owner: String,
        id: String,
    ) = db.write {
        val userId = ownerId(owner)
        val row = ownedCategory(userId, id)
        UserDefaultCategoriesTable.deleteWhere {
            (UserDefaultCategoriesTable.userId eq userId) and
                (UserDefaultCategoriesTable.categoryId eq id)
        }
        UserCategoriesTable.deleteWhere { UserCategoriesTable.id eq row[UserCategoriesTable.id] }
        Unit
    }

    override fun assign(
        owner: String,
        libraryId: String,
        categoryIds: Set<String>,
    ): Set<String> =
        db.write {
            val userId = ownerId(owner)
            if (!holds(userId, libraryId)) throw AutomationFailure(AutomationFailure.LIBRARY_NOT_FOUND)
            requireOwned(userId, categoryIds)
            val existing =
                UserLibraryEntryCategoriesTable
                    .selectAll()
                    .where {
                        (UserLibraryEntryCategoriesTable.userId eq userId) and (UserLibraryEntryCategoriesTable.libraryId eq libraryId)
                    }.associate { it[UserLibraryEntryCategoriesTable.categoryId] to it[UserLibraryEntryCategoriesTable.id] }
            val stale = existing.filterKeys { it !in categoryIds }.values.toList()
            if (stale.isNotEmpty()) UserLibraryEntryCategoriesTable.deleteWhere { UserLibraryEntryCategoriesTable.id inList stale }
            UserLibraryEntryCategoriesTable.batchInsert(categoryIds - existing.keys, shouldReturnGeneratedValues = false) { categoryId ->
                this[UserLibraryEntryCategoriesTable.userId] = userId
                this[UserLibraryEntryCategoriesTable.libraryId] = libraryId
                this[UserLibraryEntryCategoriesTable.categoryId] = categoryId
            }
            categoryIds
        }

    override fun defaultCategories(owner: String): Set<String> = db.read { loadDefaults(ownerId(owner)) }

    override fun setDefaultCategories(
        owner: String,
        categoryIds: Set<String>,
    ): Set<String> =
        db.write {
            val userId = ownerId(owner)
            requireOwned(userId, categoryIds)
            UserDefaultCategoriesTable.deleteWhere { UserDefaultCategoriesTable.userId eq userId }
            UserDefaultCategoriesTable.batchInsert(categoryIds.sorted(), shouldReturnGeneratedValues = false) { categoryId ->
                this[UserDefaultCategoriesTable.userId] = userId
                this[UserDefaultCategoriesTable.categoryId] = categoryId
            }
            loadDefaults(userId)
        }

    override fun autoAdd(owner: String): Boolean = db.read { preference(ownerId(owner))?.get(UserLibraryPreferencesTable.autoAdd) ?: false }

    override fun filters(
        owner: String,
        scope: LibraryFilterScope,
    ): LibraryFilters = db.read { StoredLibraryFilters.decode(preference(ownerId(owner))?.get(filtersColumn(scope))) }

    override fun saveFilters(
        owner: String,
        scope: LibraryFilterScope,
        changes: LibraryFilters,
    ): LibraryFilters =
        db.write {
            val userId = ownerId(owner)
            val row = preference(userId)
            val column = filtersColumn(scope)
            val updated = StoredLibraryFilters.decode(row?.get(column)).updatedBy(changes)
            val value = StoredLibraryFilters.encode(updated)
            if (row == null) {
                UserLibraryPreferencesTable.insert {
                    it[UserLibraryPreferencesTable.userId] = userId
                    it[autoAdd] = false
                    it[column] = value
                }
            } else {
                UserLibraryPreferencesTable.update({ UserLibraryPreferencesTable.id eq row[UserLibraryPreferencesTable.id] }) {
                    it[column] = value
                }
            }
            updated
        }

    private fun filtersColumn(scope: LibraryFilterScope) =
        when (scope) {
            LibraryFilterScope.PERSONAL -> UserLibraryPreferencesTable.personalFiltersJson
            LibraryFilterScope.SERVER -> UserLibraryPreferencesTable.serverFiltersJson
        }

    override fun setAutoAdd(
        owner: String,
        enabled: Boolean,
    ) = db.write {
        val userId = ownerId(owner)
        val row = preference(userId)
        if (row == null) {
            UserLibraryPreferencesTable.insert {
                it[UserLibraryPreferencesTable.userId] = userId
                it[autoAdd] = enabled
            }
        } else {
            UserLibraryPreferencesTable.update({ UserLibraryPreferencesTable.id eq row[UserLibraryPreferencesTable.id] }) {
                it[autoAdd] = enabled
            }
        }
        Unit
    }

    private fun ownerId(owner: String): Int =
        UsersTable
            .select(UsersTable.id)
            .where { UsersTable.publicId eq owner }
            .singleOrNull()
            ?.get(UsersTable.id) ?: throw AccountFailure(AccountFailure.UNAUTHENTICATED)

    private fun personalLibraryIds(userId: Int): Query =
        UserLibraryEntriesTable.select(UserLibraryEntriesTable.libraryId).where { UserLibraryEntriesTable.userId eq userId }

    private fun holds(
        userId: Int,
        libraryId: String,
    ): Boolean =
        UserLibraryEntriesTable
            .selectAll()
            .where { (UserLibraryEntriesTable.userId eq userId) and (UserLibraryEntriesTable.libraryId eq libraryId) }
            .any()

    private fun requireOwned(
        userId: Int,
        categoryIds: Set<String>,
    ) {
        for (batch in categoryIds.chunked(500)) {
            val owned =
                UserCategoriesTable
                    .selectAll()
                    .where { (UserCategoriesTable.userId eq userId) and (UserCategoriesTable.categoryId inList batch) }
                    .count()
            if (owned != batch.size.toLong()) throw AutomationFailure(AutomationFailure.CATEGORY_NOT_FOUND)
        }
    }

    private fun loadDefaults(userId: Int): Set<String> =
        UserDefaultCategoriesTable
            .selectAll()
            .where { UserDefaultCategoriesTable.userId eq userId }
            .mapTo(mutableSetOf()) { it[UserDefaultCategoriesTable.categoryId] }

    private fun preference(userId: Int): ResultRow? =
        UserLibraryPreferencesTable.selectAll().where { UserLibraryPreferencesTable.userId eq userId }.singleOrNull()

    private fun ownedCategory(
        userId: Int,
        id: String,
    ): ResultRow =
        UserCategoriesTable
            .selectAll()
            .where { (UserCategoriesTable.userId eq userId) and (UserCategoriesTable.categoryId eq id) }
            .singleOrNull() ?: throw AutomationFailure(AutomationFailure.CATEGORY_NOT_FOUND)

    private fun requireAvailableName(
        userId: Int,
        key: String,
        id: String? = null,
    ) {
        val holder =
            UserCategoriesTable
                .selectAll()
                .where { (UserCategoriesTable.userId eq userId) and (UserCategoriesTable.nameKey eq key) }
                .singleOrNull()
                ?.get(UserCategoriesTable.categoryId)
        if (holder != null && holder != id) throw AutomationFailure(AutomationFailure.CATEGORY_NAME_TAKEN)
    }
}
