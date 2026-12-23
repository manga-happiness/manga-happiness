package app.mangahappiness.infrastructure.backup.sqlite

import app.mangahappiness.application.models.BackupSourceReference
import app.mangahappiness.domain.models.backup.BackupGroup
import app.mangahappiness.infrastructure.backup.BackupCover
import app.mangahappiness.infrastructure.backup.BackupSecret
import app.mangahappiness.infrastructure.backup.BackupSnapshot
import app.mangahappiness.infrastructure.security.SecretCipher
import java.nio.file.Files
import java.nio.file.Path
import java.sql.Connection
import javax.sql.DataSource

/**
 * Backup snapshots of the live business database. `VACUUM INTO` writes one consistent instant to a
 * new file while writers go on; every later step works on that copy only: the tables outside the
 * chosen groups and the always excluded ones lose their rows (children first, so the rows that
 * depend on omitted works go with them), the installed sources become references, the encrypted
 * columns are emptied after their values were decrypted for `secrets.json` (secrets group only),
 * and a final `VACUUM` drops the freed pages so nothing removed survives in the file.
 */
internal class SqliteBackupSnapshot(
    private val live: DataSource,
    private val cipher: SecretCipher,
) {
    /** Writes the filtered copy to [target], which must not exist; on failure nothing is left there. */
    fun snapshot(
        target: Path,
        groups: Set<BackupGroup>,
    ): BackupSnapshot {
        require(Files.notExists(target)) { "The snapshot target already exists" }
        try {
            live.connection.use { SqliteBackupDatabase.vacuumInto(it, target) }
            return SqliteBackupDatabase.open(target).use { copy ->
                copy.createStatement().use { it.execute("PRAGMA journal_mode = DELETE") }
                val tables = SqliteBackupDatabase.tables(copy)
                val unclassified = BackupTablePlan.unclassified(tables)
                if (unclassified.isNotEmpty()) throw UnclassifiedTableException(unclassified.first())
                val sources = if (BackupGroup.SOURCES in groups) sources(copy) else emptyList()
                val preserveHistoryReferences = BackupGroup.READING in groups && BackupGroup.SERVER_LIBRARY !in groups
                copy.autoCommit = false
                if (preserveHistoryReferences) {
                    copy.createStatement().use { it.executeUpdate("CREATE TEMP TABLE saved_history AS SELECT * FROM reading_history") }
                }
                // Kept downloaded chapters lose their link to works the snapshot leaves out, like jobs do;
                // a restore links each output again to the work it belongs to.
                if (BackupTablePlan.keeps("downloaded_chapters", groups) && !BackupTablePlan.keeps("server_library_entries", groups)) {
                    copy.createStatement().use { it.executeUpdate("UPDATE downloaded_chapters SET library_id = NULL") }
                }
                SqliteBackupDatabase.clear(copy, tables.filterNot { BackupTablePlan.keeps(it, groups) })
                val secrets = if (BackupGroup.SECRETS in groups) secrets(copy) else emptyList()
                blankSecrets(copy)
                copy.commit()
                copy.autoCommit = true
                if (preserveHistoryReferences) restoreHistoryReferences(copy)
                copy.createStatement().use { it.execute("VACUUM") }
                BackupSnapshot(
                    SqliteBackupDatabase.schemaVersion(copy) ?: error("The snapshot has no schema history"),
                    sources,
                    secrets,
                    SqliteBackupDatabase.covers(copy),
                )
            }
        } catch (failure: Throwable) {
            Files.deleteIfExists(target)
            Files.deleteIfExists(target.resolveSibling("${target.fileName}-journal"))
            throw failure
        }
    }

    /** Removes from the snapshot [target] the rows of [covers], whose files are gone or changed since it was taken. */
    fun dropCovers(
        target: Path,
        covers: List<BackupCover>,
    ) {
        if (covers.isEmpty()) return
        SqliteBackupDatabase.open(target).use { copy ->
            copy.prepareStatement("DELETE FROM server_library_covers WHERE library_id = ?").use { statement ->
                covers.forEach {
                    statement.setString(1, it.libraryId)
                    statement.addBatch()
                }
                statement.executeBatch()
            }
        }
    }

    /** A partial backup keeps the work IDs so the restore can resolve them in its target library. */
    private fun restoreHistoryReferences(copy: Connection) {
        copy.createStatement().use { statement ->
            statement.execute("PRAGMA foreign_keys = OFF")
            try {
                statement.executeUpdate("INSERT INTO reading_history SELECT * FROM temp.saved_history")
            } finally {
                statement.execute("PRAGMA foreign_keys = ON")
            }
        }
    }

    /** The size of the live database in bytes, to check free space before a snapshot. */
    fun liveBytes(): Long =
        live.connection.use { connection ->
            connection.createStatement().use { statement ->
                statement.executeQuery("SELECT page_count * page_size FROM pragma_page_count(), pragma_page_size()").use {
                    it.next()
                    it.getLong(1)
                }
            }
        }

    /** The tables of the live schema that no backup group or treatment declares. */
    fun unclassifiedTables(): List<String> =
        live.connection.use { connection -> BackupTablePlan.unclassified(SqliteBackupDatabase.tables(connection)) }

    private fun sources(copy: Connection): List<BackupSourceReference> =
        copy.createStatement().use { statement ->
            statement
                .executeQuery(
                    """
                    SELECT i.source_id, i.repository_id, r.url, i.origin_kind, i.version, i.hash
                    FROM source_installations i LEFT JOIN source_repositories r ON r.external_id = i.repository_id
                    ORDER BY i.source_id
                    """.trimIndent(),
                ).use { rows ->
                    buildList {
                        while (rows.next()) {
                            add(
                                BackupSourceReference(
                                    sourceId = rows.getString(1),
                                    repositoryId = rows.getString(2),
                                    repositoryUrl = rows.getString(3),
                                    originKind = rows.getString(4),
                                    version = rows.getString(5),
                                    hash = rows.getString(6),
                                ),
                            )
                        }
                    }
                }
        }

    /** The decrypted secrets of the rows the copy kept, under their AAD labels. */
    private fun secrets(copy: Connection): List<BackupSecret> =
        BackupSecretColumns.all.flatMap { column ->
            val select =
                "SELECT ${(column.keys + column.column).joinToString { SqliteBackupDatabase.quote(it) }} " +
                    "FROM ${SqliteBackupDatabase.quote(column.table)} WHERE ${SqliteBackupDatabase.quote(column.column)} IS NOT NULL " +
                    "AND ${SqliteBackupDatabase.quote(column.column)} <> ?"
            copy.prepareStatement(select).use { statement ->
                statement.setString(1, BackupSecretColumns.BLANK)
                statement.executeQuery().use { rows ->
                    buildList {
                        while (rows.next()) {
                            val keys = column.keys.indices.map { rows.getString(it + 1) }
                            val label = column.label(keys)
                            add(BackupSecret(label, cipher.decrypt(rows.getString(column.keys.size + 1), label)))
                        }
                    }
                }
            }
        }

    private fun blankSecrets(copy: Connection) {
        BackupSecretColumns.all.forEach { column ->
            val value = if (column.notNull) "?" else "NULL"
            copy
                .prepareStatement(
                    "UPDATE ${SqliteBackupDatabase.quote(column.table)} SET ${SqliteBackupDatabase.quote(column.column)} = $value",
                ).use { statement ->
                    if (column.notNull) statement.setString(1, BackupSecretColumns.BLANK)
                    statement.executeUpdate()
                }
        }
    }
}
