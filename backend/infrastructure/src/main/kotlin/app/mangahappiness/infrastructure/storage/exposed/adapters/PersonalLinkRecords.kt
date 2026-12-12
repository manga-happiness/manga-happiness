package app.mangahappiness.infrastructure.storage.exposed.adapters

import app.mangahappiness.infrastructure.storage.exposed.tables.UserDefaultCategoriesTable
import app.mangahappiness.infrastructure.storage.exposed.tables.UserLibraryEntriesTable
import app.mangahappiness.infrastructure.storage.exposed.tables.UserLibraryEntryCategoriesTable
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.inList
import org.jetbrains.exposed.v1.jdbc.batchInsert
import org.jetbrains.exposed.v1.jdbc.selectAll

/**
 * The single place that creates personal library links, inside the caller's transaction: each link
 * it creates takes its account's default personal categories. Links that already exist are left as
 * they are, categories included.
 */
internal object PersonalLinkRecords {
    /** Links [libraryIds] to the account [userId]; only the links it creates take the account's defaults. */
    fun link(
        userId: Int,
        libraryIds: Collection<String>,
    ) {
        if (libraryIds.isEmpty()) return
        val defaults = personalDefaults(userId)
        for (batch in libraryIds.distinct().chunked(500)) {
            val existing =
                UserLibraryEntriesTable
                    .selectAll()
                    .where { (UserLibraryEntriesTable.userId eq userId) and (UserLibraryEntriesTable.libraryId inList batch) }
                    .mapTo(mutableSetOf()) { it[UserLibraryEntriesTable.libraryId] }
            val created = batch.filterNot(existing::contains)
            insert(created.map { userId to it }, mapOf(userId to defaults))
        }
    }

    /** Links the new server entry [libraryId] to every account in [userIds], each with its own defaults. */
    fun linkAccounts(
        userIds: Collection<Int>,
        libraryId: String,
    ) {
        val accounts = userIds.distinct()
        if (accounts.isEmpty()) return
        val existing =
            UserLibraryEntriesTable
                .selectAll()
                .where { UserLibraryEntriesTable.libraryId eq libraryId }
                .mapTo(mutableSetOf()) { it[UserLibraryEntriesTable.userId] }
        val created = accounts.filterNot(existing::contains)
        insert(created.map { it to libraryId }, created.associateWith(::personalDefaults))
    }

    private fun insert(
        links: List<Pair<Int, String>>,
        defaults: Map<Int, List<String>>,
    ) {
        UserLibraryEntriesTable.batchInsert(links, shouldReturnGeneratedValues = false) { (userId, libraryId) ->
            this[UserLibraryEntriesTable.userId] = userId
            this[UserLibraryEntriesTable.libraryId] = libraryId
        }
        val categories = links.flatMap { (userId, libraryId) -> defaults[userId].orEmpty().map { Triple(userId, libraryId, it) } }
        UserLibraryEntryCategoriesTable.batchInsert(categories, shouldReturnGeneratedValues = false) { (userId, libraryId, categoryId) ->
            this[UserLibraryEntryCategoriesTable.userId] = userId
            this[UserLibraryEntryCategoriesTable.libraryId] = libraryId
            this[UserLibraryEntryCategoriesTable.categoryId] = categoryId
        }
    }

    private fun personalDefaults(userId: Int): List<String> =
        UserDefaultCategoriesTable
            .selectAll()
            .where { UserDefaultCategoriesTable.userId eq userId }
            .map { it[UserDefaultCategoriesTable.categoryId] }
            .sorted()
}
