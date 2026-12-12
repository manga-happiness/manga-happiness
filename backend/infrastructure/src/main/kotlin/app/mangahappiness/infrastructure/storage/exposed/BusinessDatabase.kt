package app.mangahappiness.infrastructure.storage.exposed

import app.mangahappiness.infrastructure.storage.exposed.tables.BusinessWriterTable
import org.jetbrains.exposed.v1.core.DatabaseConfig
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import org.jetbrains.exposed.v1.jdbc.update
import javax.sql.DataSource

/**
 * Short transactions over business SQLite. A block that runs inside another transaction of the
 * same database joins it, so a use case and the helpers it calls commit or roll back together.
 * Every write transaction first updates the single writer row, taking the SQLite write lock before
 * it reads what it checks, so concurrent writers are ordered instead of failing on lock upgrade.
 */
internal class BusinessDatabase(
    val database: Database,
) {
    private val committed = ThreadLocal<MutableMap<Any, () -> Unit>>()

    fun <T> read(block: () -> T): T = transact(block)

    fun <T> write(block: () -> T): T =
        transact {
            reserveWriter()
            block()
        }

    fun afterCommit(
        key: Any,
        action: () -> Unit,
    ) {
        checkNotNull(committed.get()) { "A business transaction is required" }[key] = action
    }

    private fun <T> transact(block: () -> T): T {
        if (committed.get() != null) return transaction(database) { block() }
        val actions = linkedMapOf<Any, () -> Unit>()
        committed.set(actions)
        val result =
            try {
                transaction(database) { block() }
            } finally {
                committed.remove()
            }
        actions.values.forEach { it() }
        return result
    }

    private fun reserveWriter() {
        val reserved = BusinessWriterTable.update({ BusinessWriterTable.id eq 1 }) { it[BusinessWriterTable.id] = 1 }
        check(reserved == 1) { "SQLite write coordination is unavailable" }
    }

    companion object {
        /** Connects without automatic retries: a failed block is reported once, never repeated with its effects. */
        fun connect(dataSource: DataSource): BusinessDatabase =
            BusinessDatabase(Database.connect(dataSource, databaseConfig = DatabaseConfig { defaultMaxAttempts = 1 }))
    }
}
