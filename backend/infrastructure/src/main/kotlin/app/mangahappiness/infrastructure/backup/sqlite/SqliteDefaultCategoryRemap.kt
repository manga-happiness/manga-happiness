package app.mangahappiness.infrastructure.backup.sqlite

import app.mangahappiness.domain.models.backup.BackupGroup
import java.sql.Connection

/**
 * Keeps the current default categories across a restore whose file brings a library's categories
 * but not that library's default group: before the merge it reads the defaults of `main` by
 * category name (and, for personal ones, by account), and after it points each one at the category
 * of the result with the same name (without case), in the same account. Defaults without such a
 * category are dropped and listed. With the default group in the file, the generic merge restores
 * the defaults and nothing is done here.
 */
internal class SqliteDefaultCategoryRemap private constructor(
    private val connection: Connection,
    private val server: List<Default>?,
    private val personal: List<Default>?,
) {
    /** A default by identity: the account's public id and username (null for the server) and the category's name. */
    private class Default(
        val publicId: String?,
        val username: String?,
        val name: String,
        val nameKey: String,
    )

    /** The defaults dropped for lack of a category with their name: server ones by name, personal ones as `username: name`. */
    class Discarded(
        val server: List<String>,
        val personal: List<String>,
    )

    /** Points the defaults read before the merge at the categories of the result; returns the ones dropped. */
    fun apply(): Discarded =
        Discarded(
            server?.let(::reapplyServer).orEmpty(),
            personal?.let(::reapplyPersonal).orEmpty(),
        )

    private fun reapplyServer(defaults: List<Default>): List<String> {
        execute("DELETE FROM main.server_default_categories")
        return defaults
            .filterNot { default ->
                connection
                    .prepareStatement(
                        "INSERT OR IGNORE INTO main.server_default_categories (category_id) " +
                            "SELECT category_id FROM main.server_categories WHERE name_key = ?",
                    ).use {
                        it.setString(1, default.nameKey)
                        it.executeUpdate() > 0
                    }
            }.map { it.name }
    }

    private fun reapplyPersonal(defaults: List<Default>): List<String> {
        execute("DELETE FROM main.user_default_categories")
        return defaults
            .filterNot { default ->
                connection
                    .prepareStatement(
                        "INSERT OR IGNORE INTO main.user_default_categories (user_id, category_id) " +
                            "SELECT c.user_id, c.category_id FROM main.user_categories c JOIN main.users u ON u.id = c.user_id " +
                            "WHERE u.public_id = ? AND c.name_key = ?",
                    ).use {
                        it.setString(1, default.publicId)
                        it.setString(2, default.nameKey)
                        it.executeUpdate() > 0
                    }
            }
            // Defaults of an account the restore removed are gone with it, not dropped for lack of a name.
            .filter { exists(it.publicId!!) }
            .map { "${it.username}: ${it.name}" }
    }

    private fun exists(publicId: String): Boolean =
        connection.prepareStatement("SELECT 1 FROM main.users WHERE public_id = ?").use {
            it.setString(1, publicId)
            it.executeQuery().use { result -> result.next() }
        }

    private fun execute(sql: String) {
        connection.createStatement().use { it.executeUpdate(sql) }
    }

    companion object {
        /** Reads the defaults of `main` that a restore of [groups] must carry by name, before the merge runs. */
        fun before(
            connection: Connection,
            groups: Set<BackupGroup>,
        ): SqliteDefaultCategoryRemap {
            val server =
                if (BackupGroup.SERVER_LIBRARY in groups && BackupGroup.SERVER_DEFAULT_CATEGORIES !in groups) {
                    query(
                        connection,
                        "SELECT NULL, NULL, c.name, c.name_key FROM main.server_default_categories d " +
                            "JOIN main.server_categories c ON c.category_id = d.category_id ORDER BY c.name_key",
                    )
                } else {
                    null
                }
            val personal =
                if (BackupGroup.PERSONAL_LIBRARIES in groups && BackupGroup.PERSONAL_DEFAULT_CATEGORIES !in groups) {
                    query(
                        connection,
                        "SELECT u.public_id, u.username, c.name, c.name_key FROM main.user_default_categories d " +
                            "JOIN main.user_categories c ON c.user_id = d.user_id AND c.category_id = d.category_id " +
                            "JOIN main.users u ON u.id = d.user_id ORDER BY u.username, c.name_key",
                    )
                } else {
                    null
                }
            return SqliteDefaultCategoryRemap(connection, server, personal)
        }

        private fun query(
            connection: Connection,
            sql: String,
        ): List<Default> =
            connection.createStatement().use { statement ->
                statement.executeQuery(sql).use { result ->
                    buildList {
                        while (result.next()) {
                            add(
                                Default(result.getString(1), result.getString(2), result.getString(3), result.getString(4)),
                            )
                        }
                    }
                }
            }
    }
}
