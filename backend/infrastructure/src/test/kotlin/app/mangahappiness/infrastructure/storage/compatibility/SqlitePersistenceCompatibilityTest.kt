package app.mangahappiness.infrastructure.storage.compatibility

import com.zaxxer.hikari.HikariDataSource
import org.flywaydb.core.Flyway
import org.jetbrains.exposed.v1.core.Table
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.jdbc.Database
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.transactions.transaction
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path

class SqlitePersistenceCompatibilityTest {
    @TempDir
    lateinit var temporary: Path

    private object CompatibilityReferences : Table("compatibility_references") {
        val id = integer("id").autoIncrement()
        val sourceId = text("source_id")
        val upstreamId = text("upstream_id")
        val referenceJson = text("reference_json")
        override val primaryKey = PrimaryKey(id)
    }

    @Test
    fun `Flyway and Exposed preserve generated Int keys and textual references across rollback and reopen`() {
        val path = temporary.resolve("compatibility.sqlite")
        val upstreamId = "9223372036854775807"
        val rolledBackId = "9223372036854775806"
        val reference = """{"segments":["001",{"upstreamId":"9223372036854775807"}],"signed":false}"""

        val id =
            open(path).use { (flyway, database, independentDatabase) ->
                assertEquals(
                    "1",
                    flyway
                        .info()
                        .current()
                        .version.version,
                )
                val generatedId = transaction(database) { insert("fixture", upstreamId, reference) }
                assertEquals(reference, transaction(database) { referenceJson(generatedId) })
                assertThrows<IllegalStateException> {
                    transaction(database) {
                        insert("fixture", rolledBackId, reference)
                        error("rollback after a write")
                    }
                }
                assertNull(transaction(database) { find("fixture", rolledBackId) })
                assertForeignKeyRejected { transaction(database) { insert("missing", "1", reference) } }

                // Holding the first connection forces an independent transaction on a second pooled connection.
                transaction(database) {
                    CompatibilityReferences.selectAll().count()
                    assertForeignKeyRejected { transaction(independentDatabase) { insert("missing", "2", reference) } }
                }
                generatedId
            }

        open(path).use { (flyway, database, _) ->
            transaction(database) {
                assertEquals(1L, CompatibilityReferences.selectAll().count())
                val reopened = CompatibilityReferences.selectAll().where { CompatibilityReferences.id eq id }.single()
                assertEquals(upstreamId, reopened[CompatibilityReferences.upstreamId])
                assertEquals(reference, reopened[CompatibilityReferences.referenceJson])
            }
            assertEquals(
                "1",
                flyway
                    .info()
                    .current()
                    .version.version,
            )
        }
    }

    private fun insert(
        source: String,
        upstream: String,
        reference: String,
    ): Int =
        CompatibilityReferences.insert {
            it[sourceId] = source
            it[upstreamId] = upstream
            it[referenceJson] = reference
        } get CompatibilityReferences.id

    private fun find(
        source: String,
        upstream: String,
    ) = CompatibilityReferences
        .selectAll()
        .where { (CompatibilityReferences.sourceId eq source) and (CompatibilityReferences.upstreamId eq upstream) }
        .singleOrNull()

    private fun referenceJson(id: Int) =
        CompatibilityReferences.selectAll().where { CompatibilityReferences.id eq id }.single()[CompatibilityReferences.referenceJson]

    private fun assertForeignKeyRejected(write: () -> Unit) {
        val failure = assertThrows<Exception> { write() }
        assertTrue(
            generateSequence<Throwable>(failure) { it.cause }.any { it.message.orEmpty().contains("SQLITE_CONSTRAINT_FOREIGNKEY") },
            failure.toString(),
        )
    }

    private class Opened(
        val pool: HikariDataSource,
        val flyway: Flyway,
        val database: Database,
        val independent: Database,
    ) : AutoCloseable {
        operator fun component1() = flyway

        operator fun component2() = database

        operator fun component3() = independent

        override fun close() = pool.close()
    }

    private fun open(path: Path): Opened {
        val pool = HikariDataSource().apply { jdbcUrl = "jdbc:sqlite:${path.toUri()}?foreign_keys=on&journal_mode=WAL&busy_timeout=5000" }
        val flyway =
            Flyway
                .configure()
                .dataSource(pool)
                .locations("classpath:db/compatibility")
                .cleanDisabled(true)
                .load()
        flyway.migrate()
        return Opened(pool, flyway, Database.connect(pool), Database.connect(pool))
    }
}
