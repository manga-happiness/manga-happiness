package app.mangahappiness.infrastructure.storage.exposed.adapters

import app.mangahappiness.infrastructure.storage.exposed.BusinessDatabase
import app.mangahappiness.infrastructure.storage.exposed.tables.UserLibraryEntriesTable
import app.mangahappiness.infrastructure.storage.exposed.tables.UsersTable
import org.jetbrains.exposed.v1.core.JoinType
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.select
import org.slf4j.LoggerFactory
import java.util.concurrent.ConcurrentHashMap

/** Feed invalidations for the accounts linked to the committed work. */
class ChapterUpdateEvents internal constructor(
    private val db: BusinessDatabase,
) {
    private val revisions = ConcurrentHashMap<String, Long>()

    fun revision(owner: String): Long = revisions[owner] ?: 0L

    internal fun changed(libraryId: String?) {
        if (libraryId == null) return
        db.afterCommit(this to libraryId) {
            try {
                owners(libraryId).forEach { revisions.merge(it, 1L, Long::plus) }
            } catch (failure: Exception) {
                logger.warn("Could not invalidate chapter updates after commit ({})", failure.javaClass.simpleName)
            }
        }
    }

    private fun owners(libraryId: String): List<String> =
        db.read {
            val links = UserLibraryEntriesTable
            val users = UsersTable
            links
                .join(users, JoinType.INNER, links.userId, users.id)
                .select(users.publicId)
                .where { links.libraryId eq libraryId }
                .map { it[users.publicId] }
        }

    private companion object {
        val logger = LoggerFactory.getLogger(ChapterUpdateEvents::class.java)
    }
}
