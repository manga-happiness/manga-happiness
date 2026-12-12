package app.mangahappiness.infrastructure.storage.exposed

import org.jetbrains.exposed.v1.core.BooleanColumnType
import org.jetbrains.exposed.v1.core.Column
import org.jetbrains.exposed.v1.core.ReferenceOption
import org.jetbrains.exposed.v1.core.Table
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import org.jetbrains.exposed.v1.jdbc.vendors.currentDialectMetadata

/**
 * Compares the Exposed mapping with the schema that Flyway migrated and reports every difference.
 * It reads the schema only through the dialect metadata and never changes it.
 *
 * SQLite specifics: declared types are compared by affinity; the `INTEGER PRIMARY KEY` column
 * reports itself as nullable, so its nullability is not compared; inline `UNIQUE` constraints are
 * unnamed `sqlite_autoindex_*` indexes, compared by column set; function-based indexes report no
 * columns, so they are compared by name, uniqueness and the presence of functions.
 */
internal class SchemaMappingValidator(
    private val database: Database,
) {
    /** Throws [SchemaMappingException] with every difference between [tables] and the database. */
    fun validate(tables: List<Table>) {
        val differences = differences(tables)
        if (differences.isNotEmpty()) throw SchemaMappingException(differences)
    }

    fun differences(tables: List<Table>): List<String> =
        transaction(database) {
            val metadata = currentDialectMetadata
            val existing =
                metadata
                    .allTablesNames()
                    .map(::plain)
                    .filterNot(::internalTable)
                    .toSet()
            val mapped = tables.associateBy { plain(it.tableName) }
            val differences = mutableListOf<String>()
            mapped.keys
                .filterNot(existing::contains)
                .sorted()
                .forEach { differences += "table $it is mapped but does not exist" }
            existing.filterNot(mapped::containsKey).sorted().forEach { differences += "table $it exists but is not mapped" }
            val present = mapped.filterKeys(existing::contains).values.toTypedArray()
            if (present.isEmpty()) return@transaction differences
            val columns = metadata.tableColumns(*present)
            val indices = metadata.existingIndices(*present)
            val primaryKeys = metadata.existingPrimaryKeys(*present)
            present.forEach { table ->
                val name = plain(table.tableName)
                val actual = columns[table].orEmpty().associateBy { plain(it.name) }
                val key =
                    table.primaryKey
                        ?.columns
                        .orEmpty()
                        .map { plain(it.name) }
                        .toSet()
                table.columns.forEach { column ->
                    val columnName = plain(column.name)
                    val database = actual[columnName]
                    when {
                        database == null -> {
                            differences += "missing column $name.$columnName: mapped but not in the schema"
                        }

                        affinity(database.jdbcType) != affinity(column) -> {
                            differences += "column $name.$columnName has type ${affinity(database.jdbcType)}, mapped as ${affinity(column)}"
                        }

                        columnName !in key && database.nullable != column.columnType.nullable -> {
                            differences +=
                                "column $name.$columnName is ${nullability(
                                    database.nullable,
                                )}, mapped as ${nullability(column.columnType.nullable)}"
                        }
                    }
                }
                val mappedColumns = table.columns.map { plain(it.name) }.toSet()
                actual.keys
                    .filterNot(
                        mappedColumns::contains,
                    ).sorted()
                    .forEach { differences += "column $name.$it exists but is not mapped" }
                val databaseKey =
                    primaryKeys[table]
                        ?.columnNames
                        .orEmpty()
                        .map(::plain)
                        .toSet()
                if (databaseKey != key) differences += "table $name has primary key $databaseKey, mapped as $key"
                differences += indexDifferences(name, table, indices[table].orEmpty())
                differences += foreignKeyDifferences(name, table)
            }
            differences
        }

    private fun indexDifferences(
        name: String,
        table: Table,
        existing: List<org.jetbrains.exposed.v1.core.Index>,
    ): List<String> {
        val differences = mutableListOf<String>()
        val unnamed = existing.filter { it.indexName.startsWith(AUTOINDEX) }
        val named = existing.filterNot { it.indexName.startsWith(AUTOINDEX) }.associateBy { plain(it.indexName) }
        val declared = table.indices.associateBy { plain(it.indexName) }
        // Inline UNIQUE constraints: the mapping declares them as unique indexes without a name of its own.
        val inline = unnamed.map { index -> index.columns.map { plain(it.name) }.toSet() }.toSet()
        val anonymous =
            table.indices
                .filter { it.customName == null && it.unique && it.functions == null && it.filterCondition == null }
                .map { index -> index.columns.map { plain(it.name) }.toSet() }
                .toSet()
        (inline - anonymous).forEach { differences += "table $name has a unique constraint on $it that is not mapped" }
        (anonymous - inline).forEach { differences += "table $name maps a unique constraint on $it that does not exist" }
        named.forEach { (indexName, index) ->
            val mapped = declared[indexName]
            if (mapped == null || mapped.customName == null) {
                differences += "index $indexName on $name exists but is not mapped"
                return@forEach
            }
            val functional = !index.functions.isNullOrEmpty()
            if (mapped.unique !=
                index.unique
            ) {
                differences += "index $indexName on $name has unique=${index.unique}, mapped as ${mapped.unique}"
            }
            if (functional != !mapped.functions.isNullOrEmpty()) differences += "index $indexName on $name differs in its functions"
            // The SQLite driver does not report partial conditions; only a reported one can differ.
            if (index.filterCondition != null && mapped.filterCondition == null) {
                differences += "index $indexName on $name is partial but mapped as complete"
            }
            if (!functional) {
                val databaseColumns = index.columns.map { plain(it.name) }
                val mappedColumns = mapped.columns.map { plain(it.name) }
                if (databaseColumns != mappedColumns) {
                    differences += "index $indexName on $name has columns $databaseColumns, mapped as $mappedColumns"
                }
            }
        }
        declared
            .filter { (indexName, index) -> index.customName != null && indexName !in named }
            .keys
            .sorted()
            .forEach { differences += "index $it on $name is mapped but does not exist" }
        return differences
    }

    /**
     * Foreign keys are compared by their column pairs. The SQLite driver reports every unnamed
     * foreign key of a table under the same empty name, so the metadata merges them into one group
     * whose pairs stay exact; the delete rule of a group is compared only when the mapping gives the
     * whole group a single rule. A column in two foreign keys keeps only one pair in that group.
     */
    private fun foreignKeyDifferences(
        name: String,
        table: Table,
    ): List<String> {
        fun pair(entry: Map.Entry<Column<*>, Column<*>>) =
            "${plain(entry.key.name)} -> ${plain(entry.value.table.tableName)}.${plain(entry.value.name)}"

        val groups = currentDialectMetadata.columnConstraints(table).values.flatten()
        val existing = groups.flatMap { it.references.entries.map(::pair) }.toSet()
        val mappedRules = table.foreignKeys.flatMap { key -> key.references.entries.map { pair(it) to rule(key.deleteRule) } }.toMap()
        // A column in two foreign keys appears once in the merged group, so its other pair cannot be read back.
        val confirmedSources = existing.filter(mappedRules::containsKey).map { it.substringBefore(" -> ") }.toSet()
        val missing = (mappedRules.keys - existing).filterNot { it.substringBefore(" -> ") in confirmedSources }
        val differences =
            (
                (existing - mappedRules.keys).sorted().map { "table $name has foreign key $it that is not mapped" } +
                    missing.sorted().map { "table $name maps foreign key $it that does not exist" }
            ).toMutableList()
        groups.forEach { group ->
            val rules =
                group.references.entries
                    .mapNotNull { mappedRules[pair(it)] }
                    .toSet()
            val databaseRule = rule(group.deleteRule)
            if (rules.size == 1 && rules.single() != databaseRule) {
                val pairs = group.references.entries.map(::pair)
                differences += "table $name has foreign key $pairs on delete $databaseRule, mapped as ${rules.single()}"
            }
        }
        return differences
    }

    private fun rule(option: ReferenceOption?) = option ?: ReferenceOption.NO_ACTION

    private fun affinity(column: Column<*>): String {
        if (column.columnType is BooleanColumnType) return INTEGER
        return affinity(column.columnType.sqlType())
    }

    /** SQLite type affinity of a declared type name, by the rules of the SQLite documentation. */
    private fun affinity(declared: String): String {
        val type = declared.uppercase()
        return when {
            "INT" in type -> INTEGER
            "CHAR" in type || "CLOB" in type || "TEXT" in type -> TEXT
            "BLOB" in type || type.isEmpty() -> BLOB
            "REAL" in type || "FLOA" in type || "DOUB" in type -> REAL
            else -> NUMERIC
        }
    }

    /** Affinity of a JDBC type code reported by the SQLite driver for a column. */
    private fun affinity(jdbcType: Int): String =
        when (jdbcType) {
            in JDBC_INTEGER -> INTEGER
            in JDBC_TEXT -> TEXT
            in JDBC_BLOB -> BLOB
            in JDBC_REAL -> REAL
            else -> NUMERIC
        }

    private fun nullability(nullable: Boolean) = if (nullable) "nullable" else "not null"

    private fun plain(identifier: String) = identifier.trim('"', '`').substringAfterLast('.').lowercase()

    private fun internalTable(name: String) = name.startsWith("sqlite_") || name == FLYWAY_HISTORY

    private companion object {
        const val AUTOINDEX = "sqlite_autoindex_"
        const val FLYWAY_HISTORY = "flyway_schema_history"
        const val INTEGER = "INTEGER"
        const val TEXT = "TEXT"
        const val BLOB = "BLOB"
        const val REAL = "REAL"
        const val NUMERIC = "NUMERIC"

        // Standard JDBC type codes.
        val JDBC_INTEGER = setOf(4, -5, 5, -6, 16, -7)
        val JDBC_TEXT = setOf(12, 1, 2005, -1, -9, -15, 2011)
        val JDBC_BLOB = setOf(2004, -2, -3, -4)
        val JDBC_REAL = setOf(7, 6, 8)
    }
}
