package app.mangahappiness.infrastructure.backup.sqlite

import app.mangahappiness.domain.models.backup.BackupGroup
import java.nio.file.Path
import java.sql.Connection

/** One foreign key of [table]: its [columns] reference [parentColumns] of [parent]. */
internal class SqliteForeignKey(
    val table: String,
    val columns: List<String>,
    val parent: String,
    val parentColumns: List<String>,
    val onDelete: String,
) {
    /** True when deleting a parent row fails while this key still references it. */
    val blocksDelete: Boolean get() = onDelete == "NO ACTION" || onDelete == "RESTRICT"
}

/**
 * Replaces the groups a backup contains in a copy of the live database (`main`), reading the backup
 * copy attached as `backup`. Each table of a replaced group follows its identity in
 * [BackupTablePlan]: a keyed table deletes its rows absent from the backup (the schema's
 * `ON DELETE CASCADE` takes their dependents, in groups outside the file too), updates the matching
 * ones in place, keeping their numeric id and with it their dependents, and inserts the new ones; a
 * table without a key has no dependents outside its group and is replaced as a whole. Numeric
 * references are mapped through the stable identity of the row they point at, and a backup row whose
 * parent is not in the result is left out (or loses an optional reference). Tables of groups outside
 * the file are untouched. [account] keeps the restoring administrator's account and the rows of the
 * account groups it lists, when the backup does not have that account.
 */
internal class SqliteGroupMerge(
    private val connection: Connection,
) {
    /** The account to keep, by public id, and the account groups whose rows of it stay. */
    class Account(
        val publicId: String,
        val keptGroups: Set<BackupGroup>,
    )

    private val tables = SqliteBackupDatabase.tables(connection)
    private val keys = tables.associateWith(::foreignKeys)
    private val columns = mutableMapOf<String, List<Pair<String, Boolean>>>()

    /** Every foreign key of the schema, by child table. */
    fun foreignKeys(): Map<String, List<SqliteForeignKey>> = keys

    /** Replaces [groups] of `main` with their rows in `backup`, keeping [account] when given. */
    fun merge(
        groups: Set<BackupGroup>,
        account: Account?,
    ) {
        val replaced = tables.filter { BackupTablePlan.groupOf(it) in groups }
        replaced.forEach { table ->
            val key = BackupTablePlan.keyOf(table) ?: return@forEach
            check(hasUniqueIndex(table, key)) { "The stable key of $table has no unique index" }
        }
        val parentsFirst = order(replaced)
        parentsFirst.asReversed().forEach { table -> delete(table, kept(table, account)) }
        // Ordered lists keep a unique position: the kept rows step aside before the backup's positions arrive.
        ORDERED_LISTS.filter { it in replaced }.forEach { table ->
            execute("UPDATE main.${q(table)} SET position = -position - 1")
        }
        parentsFirst.forEach(::insert)
        // Stored thumbnails stay only for chapters the restored lists still have (the cascade took removed works');
        // their files are swept at the next start, before anything serves them.
        if ("server_library_chapters" in replaced) {
            execute(
                "DELETE FROM main.server_library_chapter_thumbnails WHERE NOT EXISTS (SELECT 1 FROM main.server_library_chapters c " +
                    "WHERE c.library_id = server_library_chapter_thumbnails.library_id " +
                    "AND c.chapter_id = server_library_chapter_thumbnails.chapter_id)",
            )
        }
    }

    /** True when [table] has a unique index on exactly [columns], which updating a row in place by them needs. */
    fun hasUniqueIndex(
        table: String,
        columns: List<String>,
    ): Boolean {
        val indexes =
            connection.prepareStatement("SELECT name FROM pragma_index_list(?, 'main') WHERE \"unique\" = 1").use { statement ->
                statement.setString(1, table)
                statement.executeQuery().use { buildList { while (it.next()) add(it.getString(1)) } }
            }
        return indexes.any { index ->
            connection.prepareStatement("SELECT name FROM pragma_index_info(?, 'main') ORDER BY seqno").use { statement ->
                statement.setString(1, index)
                statement.executeQuery().use { buildList { while (it.next()) add(it.getString(1)) } } == columns
            }
        }
    }

    /** The condition, on alias `t`, of the rows of [table] the merge keeps for [account]; null when none. */
    private fun kept(
        table: String,
        account: Account?,
    ): String? {
        if (account == null) return null
        val group = BackupTablePlan.groupOf(table)
        if (group != BackupGroup.USERS && group !in account.keptGroups) return null
        return owned(table, "t", literal(account.publicId), 0)
    }

    /** The condition that a row of [table] (alias [alias]) belongs to the account [publicId], following its references to `users`. */
    private fun owned(
        table: String,
        alias: String,
        publicId: String,
        depth: Int,
    ): String? {
        if (table == "users") return "$alias.public_id = $publicId"
        if (depth > MAX_DEPTH) return null
        val references = keys.getValue(table)
        references.firstOrNull { it.parent == "users" }?.let { key ->
            val column = key.columns.single()
            return if (key.parentColumns.single() == "public_id") {
                "$alias.${q(column)} = $publicId"
            } else {
                "$alias.${q(column)} = (SELECT id FROM main.users WHERE public_id = $publicId)"
            }
        }
        for (key in references) {
            val inner = "o$depth"
            val condition = owned(key.parent, inner, publicId, depth + 1) ?: continue
            val join = key.columns.indices.joinToString(" AND ") { "$inner.${q(key.parentColumns[it])} = $alias.${q(key.columns[it])}" }
            return "EXISTS (SELECT 1 FROM main.${q(key.parent)} $inner WHERE $join AND $condition)"
        }
        return null
    }

    /**
     * Deletes the rows of [table] that the backup replaces: every row without a key, the rows absent
     * from the backup with one; [kept] rows stay. Rows of other tables that would block the deletion
     * (references without a delete action, as from execution state) go first.
     */
    private fun delete(
        table: String,
        kept: String?,
    ) {
        val key = BackupTablePlan.keyOf(table)
        val conditions = mutableListOf<String>()
        if (key != null) {
            val match = key.joinToString(" AND ") { "x.${q(it)} = t.${q(it)}" }
            conditions += "NOT EXISTS (SELECT 1 FROM backup.${q(table)} x WHERE $match)"
        }
        if (kept != null) conditions += "NOT ($kept)"
        val doomed = conditions.joinToString(" AND ").ifEmpty { "1" }
        keys.values.flatten().filter { it.parent == table && it.blocksDelete && it.table != table }.forEach { child ->
            val join = child.columns.indices.joinToString(" AND ") { "t.${q(child.parentColumns[it])} = c.${q(child.columns[it])}" }
            execute("DELETE FROM main.${q(child.table)} AS c WHERE EXISTS (SELECT 1 FROM main.${q(table)} t WHERE $join AND $doomed)")
        }
        execute("DELETE FROM main.${q(table)} AS t WHERE $doomed")
    }

    /** Inserts the backup rows of [table] (updating the matching ones of a keyed table in place). */
    private fun insert(table: String) {
        val names = columns(table).map { it.first }.filter { it != "id" }
        val values = names.associateWith { "b.${q(it)}" }.toMutableMap()
        val filters = mutableListOf<String>()
        for (column in names) values[column] = mapped(table, column, "b.${q(column)}")
        for (key in keys.getValue(table)) {
            if (key.parent !in tables || key.parent == table) continue
            val join =
                key.columns.indices.joinToString(" AND ") {
                    "p.${q(key.parentColumns[it])} = ${mapped(table, key.columns[it], "b.${q(key.columns[it])}")}"
                }
            val present = "EXISTS (SELECT 1 FROM main.${q(key.parent)} p WHERE $join)"
            val first = key.columns.first()
            val nullable = key.columns.size == 1 && columns(table).first { it.first == first }.second
            if (nullable) {
                values[first] = "CASE WHEN b.${q(first)} IS NOT NULL AND $present THEN ${values.getValue(first)} ELSE NULL END"
            } else {
                filters += "(b.${q(first)} IS NULL OR $present)"
            }
        }
        val target = names.joinToString { q(it) }
        val select = names.joinToString { values.getValue(it) }
        val where = (listOf("1") + filters).joinToString(" AND ")
        val key = BackupTablePlan.keyOf(table)
        val upsert =
            if (key == null) {
                ""
            } else {
                val updates = names.filter { it !in key }.joinToString { "${q(it)} = excluded.${q(it)}" }
                // A table that is only its key has nothing to update in a row that stays.
                " ON CONFLICT (${key.joinToString { q(it) }}) DO " + if (updates.isEmpty()) "NOTHING" else "UPDATE SET $updates"
            }
        execute("INSERT INTO main.${q(table)} ($target) SELECT $select FROM backup.${q(table)} b WHERE $where$upsert")
    }

    /**
     * The value of [column] of [table] in the result for the backup value [value]: a reference to a
     * numeric id becomes the id of the row with the same stable identity in `main`; a column that
     * references another column carries the mapping of that column.
     */
    private fun mapped(
        table: String,
        column: String,
        value: String,
        depth: Int = 0,
    ): String {
        if (depth > MAX_DEPTH) return value
        val key = keys.getValue(table).firstOrNull { column in it.columns && it.parent != table } ?: return value
        val parentColumn = key.parentColumns[key.columns.indexOf(column)]
        if (parentColumn != "id") return mapped(key.parent, parentColumn, value, depth + 1)
        val identity =
            BackupTablePlan.keyOf(key.parent) ?: throw IllegalStateException("${key.parent} is referenced by id without a stable key")
        val join = identity.joinToString(" AND ") { "x.${q(it)} = m.${q(it)}" }
        return "(SELECT m.id FROM main.${q(key.parent)} m JOIN backup.${q(key.parent)} x ON $join WHERE x.id = $value)"
    }

    /** [tables] with every parent before the tables that reference it. */
    private fun order(tables: List<String>): List<String> {
        val ordered = mutableListOf<String>()

        fun visit(
            table: String,
            visiting: MutableSet<String>,
        ) {
            if (table in ordered || !visiting.add(table)) return
            keys
                .getValue(table)
                .map { it.parent }
                .filter { it in tables && it != table }
                .forEach { visit(it, visiting) }
            ordered += table
        }
        tables.forEach { visit(it, mutableSetOf()) }
        return ordered
    }

    private fun foreignKeys(table: String): List<SqliteForeignKey> =
        connection
            .prepareStatement(
                "SELECT id, seq, \"table\", \"from\", \"to\", on_delete FROM pragma_foreign_key_list(?, 'main') ORDER BY id, seq",
            ).use { statement ->
                statement.setString(1, table)
                statement.executeQuery().use { result ->
                    val rows = buildList { while (result.next()) add(List(6) { result.getString(it + 1) }) }
                    rows.groupBy { it[0] }.values.map { parts ->
                        SqliteForeignKey(
                            table,
                            parts.map { it[3] },
                            parts.first()[2],
                            parts.map { it[4] ?: "id" },
                            parts.first()[5],
                        )
                    }
                }
            }

    /** The columns of [table] and whether each accepts null. */
    private fun columns(table: String): List<Pair<String, Boolean>> =
        columns.getOrPut(table) {
            connection.prepareStatement("SELECT name, \"notnull\" FROM pragma_table_info(?, 'main') ORDER BY cid").use { statement ->
                statement.setString(1, table)
                statement.executeQuery().use { result ->
                    buildList { while (result.next()) add(result.getString(1) to (result.getInt(2) == 0)) }
                }
            }
        }

    private fun execute(sql: String) {
        connection.createStatement().use { it.executeUpdate(sql) }
    }

    private fun q(identifier: String) = SqliteBackupDatabase.quote(identifier)

    companion object {
        private const val MAX_DEPTH = 4

        /** The keyed tables with a unique `position` column. */
        private val ORDERED_LISTS = listOf("outbound_proxies", "challenge_solvers", "real_time_conversion_rules")

        /** Replaces [groups] of the copy at [target] with their rows in the copy at [backup], as a restore does. */
        fun merge(
            target: Path,
            backup: Path,
            groups: Set<BackupGroup>,
            account: Account?,
        ) {
            SqliteBackupDatabase.open(target).use { connection ->
                SqliteBackupDatabase.attach(connection, backup, "backup")
                SqliteGroupMerge(connection).merge(groups, account)
            }
        }

        private val PUBLIC_ID = Regex("[0-9A-Za-z-]{1,64}")

        private fun literal(publicId: String): String {
            require(PUBLIC_ID.matches(publicId)) { "Invalid public id" }
            return "'$publicId'"
        }
    }
}
