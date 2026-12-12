package app.mangahappiness.infrastructure.storage.compatibility

import org.flywaydb.core.Flyway
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path

class SqliteBusinessSchemaCompatibilityTest {
    @TempDir
    lateinit var temporary: Path

    @Test
    fun `the baseline creates the full business schema and changed preferences survive a reopen`() {
        val baseline = database("1", "classpath:db/migration")
        assertEquals(listOf("1"), baseline.info().pending().map { it.version.version })
        assertEquals(1, baseline.migrate().migrationsExecuted)
        assertEquals(0, database("1", "classpath:db/migration").migrate().migrationsExecuted)
        // The migrations after the baseline, then V90 checks the schema and changes preferences.
        database("latest", "classpath:db/migration").migrate()
        assertEquals(1, database("90").migrate().migrationsExecuted)
        assertEquals(0, database("90").migrate().migrationsExecuted)
        assertEquals(1, database("91").migrate().migrationsExecuted)
        assertEquals(0, database("91").migrate().migrationsExecuted)
    }

    private fun database(
        target: String,
        vararg locations: String = arrayOf("classpath:db/migration", "classpath:db/compatibility-business"),
    ): Flyway =
        Flyway
            .configure()
            .dataSource("jdbc:sqlite:${temporary.resolve("business.sqlite").toUri()}?foreign_keys=on", null, null)
            .locations(*locations)
            .target(target)
            .cleanDisabled(true)
            .load()
}
