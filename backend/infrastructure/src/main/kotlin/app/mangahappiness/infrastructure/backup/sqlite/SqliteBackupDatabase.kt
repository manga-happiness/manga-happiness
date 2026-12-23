package app.mangahappiness.infrastructure.backup.sqlite

import app.mangahappiness.infrastructure.backup.BackupCover
import java.nio.file.Path
import java.sql.Connection
import java.sql.DriverManager

/**
 * JDBC access to standalone copies of the business database (backup snapshots, prepared restores,
 * safety copies). This package is the only place of the project allowed to use JDBC and native SQL;
 * every statement here touches a copy, except `VACUUM INTO` reading the live database.
 */
internal object SqliteBackupDatabase {
    /** Opens the SQLite file at [path] with foreign keys on, the way the application opens its database. */
    fun open(path: Path): Connection =
        DriverManager.getConnection("jdbc:sqlite:${path.toAbsolutePath()}").also { connection ->
            connection.createStatement().use { it.execute("PRAGMA foreign_keys = ON") }
            connection.createStatement().use { it.execute("PRAGMA busy_timeout = 5000") }
        }

    /** Copies the database of [live] to [target] as one consistent instant, without blocking writers. */
    fun vacuumInto(
        live: Connection,
        target: Path,
    ) {
        live.prepareStatement("VACUUM INTO ?").use { statement ->
            statement.setString(1, target.toAbsolutePath().toString())
            statement.execute()
        }
    }

    /** Attaches the copy at [path] to [connection] as [alias] (outside any transaction). */
    fun attach(
        connection: Connection,
        path: Path,
        alias: String,
    ) {
        connection.prepareStatement("ATTACH DATABASE ? AS ${quote(alias)}").use {
            it.setString(1, path.toAbsolutePath().toString())
            it.execute()
        }
    }

    /** The user tables of [connection], in creation order. */
    fun tables(connection: Connection): List<String> =
        connection.createStatement().use { statement ->
            statement.executeQuery("SELECT name FROM sqlite_schema WHERE type = 'table' AND name NOT LIKE 'sqlite_%' ORDER BY rowid").use {
                buildList { while (it.next()) add(it.getString(1)) }
            }
        }

    /** The tables [table] references through foreign keys. */
    fun parents(
        connection: Connection,
        table: String,
    ): Set<String> =
        connection.prepareStatement("SELECT DISTINCT \"table\" FROM pragma_foreign_key_list(?)").use { statement ->
            statement.setString(1, table)
            statement.executeQuery().use { buildSet { while (it.next()) add(it.getString(1)) } }
        }

    /** Row count of every user table. */
    fun rowCounts(connection: Connection): Map<String, Long> =
        tables(connection).associateWith { table ->
            connection.createStatement().use { statement ->
                statement.executeQuery("SELECT count(*) FROM ${quote(table)}").use {
                    it.next()
                    it.getLong(1)
                }
            }
        }

    /** The text values of [columns] in every row of [table], in rowid order. */
    fun rows(
        connection: Connection,
        table: String,
        columns: List<String>,
    ): List<List<String?>> =
        connection.createStatement().use { statement ->
            statement.executeQuery("SELECT ${columns.joinToString { quote(it) }} FROM ${quote(table)} ORDER BY rowid").use { result ->
                buildList { while (result.next()) add(columns.indices.map { result.getString(it + 1) }) }
            }
        }

    /** The covers the rows of [connection] describe. */
    fun covers(connection: Connection): List<BackupCover> =
        rows(connection, "server_library_covers", listOf("library_id", "sha256", "content_type", "bytes"))
            .map { BackupCover(it[0]!!, it[1]!!, it[2]!!, it[3]!!.toLong()) }

    /** The newest successfully applied Flyway version recorded in [connection], or null without a history. */
    fun schemaVersion(connection: Connection): String? {
        if ("flyway_schema_history" !in tables(connection)) return null
        return connection.createStatement().use { statement ->
            statement
                .executeQuery(
                    "SELECT version FROM flyway_schema_history WHERE success = 1 AND version IS NOT NULL ORDER BY installed_rank DESC LIMIT 1",
                ).use { if (it.next()) it.getString(1) else null }
        }
    }

    /** Deletes every row of [tables], children before the parents they reference, so foreign key actions apply. */
    fun clear(
        connection: Connection,
        tables: Collection<String>,
    ) {
        val pending = tables.toMutableSet()
        val parents = pending.associateWith { parents(connection, it) }
        val ordered = mutableListOf<String>()

        // A table is cleared after every pending table that references it.
        fun visit(
            table: String,
            visiting: MutableSet<String>,
        ) {
            if (table in ordered || !visiting.add(table)) return
            pending.filter { child -> table in parents.getValue(child) && child != table }.forEach { visit(it, visiting) }
            ordered += table
        }
        pending.forEach { visit(it, mutableSetOf()) }
        ordered.forEach { table -> connection.createStatement().use { it.executeUpdate("DELETE FROM ${quote(table)}") } }
    }

    /** Row counts of the copy at [path]; for analysis and tests, which never open a copy themselves. */
    fun rowCounts(path: Path): Map<String, Long> = open(path).use(::rowCounts)

    /** The text values of [columns] in [table] of the copy at [path]. */
    fun rows(
        path: Path,
        table: String,
        columns: List<String>,
    ): List<List<String?>> = open(path).use { rows(it, table, columns) }

    fun quote(identifier: String): String = "\"" + identifier.replace("\"", "\"\"") + "\""
}
