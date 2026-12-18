package app.mangahappiness.server.composition

import app.mangahappiness.application.stores.SettingsStore
import app.mangahappiness.server.http.components
import app.mangahappiness.server.http.session
import app.mangahappiness.server.testing.TestServer
import org.flywaydb.core.Flyway
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.api.parallel.ResourceLock
import java.nio.file.Files
import java.nio.file.Path

class PersistenceStartupTest {
    @TempDir
    lateinit var directory: Path

    @Test
    @ResourceLock("system-properties")
    fun `YAML preserves default bind options and environment and command line precedence`() {
        val defaults = ServerSettings()
        assertEquals("127.0.0.1", defaults.string("manga.bind", ""))
        assertEquals(8080, defaults.int("manga.port", 0))
        assertTrue(defaults.boolean("manga.scheduler-enabled", false))
        open(directory.resolve("defaults")).use {
            assertEquals(1, it.persistence.dataSource.minimumIdle)
            assertEquals(4, it.persistence.dataSource.maximumPoolSize)
        }
        // The YAML reads each value from the variable it names; a JVM property of that name stands in for it here.
        val environment =
            mapOf(
                "MANGA_BIND" to "0.0.0.0",
                "MANGA_PORT" to "9090",
                "MANGA_SQLITE_POOL_MINIMUM_IDLE" to "2",
                "MANGA_SQLITE_POOL_MAXIMUM_SIZE" to "6",
            )
        environment.forEach { (name, value) -> System.setProperty(name, value) }
        try {
            val settings = ServerSettings.fromArguments(arrayOf("--manga.port=9091"))
            assertEquals("0.0.0.0", settings.string("manga.bind", ""))
            assertEquals(9091, settings.int("manga.port", 0))
            open(directory.resolve("overrides"), base = settings).use {
                assertEquals(2, it.persistence.dataSource.minimumIdle)
                assertEquals(6, it.persistence.dataSource.maximumPoolSize)
            }
        } finally {
            environment.keys.forEach(System::clearProperty)
        }
    }

    @Test
    fun `creating and reopening a blank business directory leaves sibling outputs and runtime state intact`() {
        val business = directory.resolve("fresh")
        val download = Files.writeString(directory.resolve("existing.cbz"), "download")
        val runtime = Files.writeString(directory.resolve("runtime-profile"), "runtime")
        open(business).use {
            val settings = it.get(SettingsStore::class.java)
            settings.saveSettings(settings.settings().copy(saveAsCbz = false))
            assertEquals(
                "15",
                it.persistence.flyway
                    .info()
                    .current()
                    .version.version,
            )
        }
        assertTrue(Files.isRegularFile(business.resolve("data").resolve("business.sqlite")))
        open(business).use { assertFalse(it.get(SettingsStore::class.java).settings().saveAsCbz) }
        assertEquals("download", Files.readString(download))
        assertEquals("runtime", Files.readString(runtime))
    }

    @Test
    fun `unmanaged schema and changed checksums block startup and retain their original history`() {
        val unmanaged = directory.resolve("unmanaged")
        fixture(unmanaged, "classpath:db/startup-unmanaged", table = "fixture_history").migrate()
        rejected(unmanaged, "Non-empty schema")
        assertEquals(1, fixture(unmanaged, "classpath:db/startup-unmanaged", table = "fixture_history").info().applied().size)
        assertTrue(fixture(unmanaged, "classpath:db/migration").info().applied().isEmpty())

        val checksum = directory.resolve("checksum")
        val original = open(checksum).use(::appliedHistory)
        assertTrue(original.isNotEmpty())
        rejected(checksum, "checksum mismatch", "classpath:db/startup-checksum")
        assertEquals(original, open(checksum).use(::appliedHistory))
    }

    @Test
    fun `a database migrated before the baseline is rejected without changes`() {
        val legacy = directory.resolve("pre-baseline")
        // The first two migrations of the history from before the launch, which the baseline replaced.
        assertEquals(2, fixture(legacy, "classpath:db/pre-baseline").migrate().migrationsExecuted)
        val database = legacy.resolve("data").resolve("business.sqlite")
        val before = Files.readAllBytes(database)
        rejected(legacy, "Validate failed")
        assertTrue(before.contentEquals(Files.readAllBytes(database)), "the database must stay unchanged")
        assertEquals(listOf("1", "2"), fixture(legacy, "classpath:db/pre-baseline").info().applied().map { it.version.version })
    }

    /** Applied migrations as rank, version, checksum and outcome, to detect a rewritten history. */
    private fun appliedHistory(components: ApplicationComponents) =
        components.persistence.flyway
            .info()
            .applied()
            .map { listOf(it.installedRank, it.version?.version, it.checksum, it.state.isFailed) }

    @Test
    fun `divergent schema and unsuccessful DDL block startup and rolled back DDL can be retried`() {
        val divergent = directory.resolve("divergent")
        open(divergent).close()
        fixture(divergent, "classpath:db/migration,classpath:db/startup-divergent").migrate()
        rejected(divergent, "missing column", "classpath:db/migration,classpath:db/startup-divergent")

        // Differences that only the mapping check sees: nullability and type of a required column.
        for ((fixture, diagnostic) in listOf(
            "startup-nullable" to "column challenge_solver_settings.max_concurrent is nullable, mapped as not null",
            "startup-type" to "column challenge_solver_settings.max_concurrent has type TEXT, mapped as INTEGER",
        )) {
            val business = directory.resolve(fixture)
            open(business).close()
            val locations = "classpath:db/migration,classpath:db/$fixture"
            fixture(business, locations).migrate()
            val schema = Files.readAllBytes(business.resolve("data").resolve("business.sqlite"))
            rejected(business, diagnostic, locations)
            assertTrue(
                schema.contentEquals(Files.readAllBytes(business.resolve("data").resolve("business.sqlite"))),
                "$fixture must stay unchanged",
            )
        }

        val rollback = directory.resolve("rollback")
        open(rollback).close()
        rejected(rollback, "already exists", "classpath:db/migration,classpath:db/startup-broken")
        open(rollback, mapOf("manga.sqlite.migration-locations" to "classpath:db/migration,classpath:db/startup-retry")).use {
            assertEquals(
                "80",
                it.persistence.flyway
                    .info()
                    .current()
                    .version.version,
            )
        }
    }

    /**
     * A full server start with [locations] fails with [diagnostic]: no component is handed out, the
     * server never listens and the scheduled queue never starts.
     */
    private fun rejected(
        business: Path,
        diagnostic: String,
        locations: String = "classpath:db/migration",
    ) {
        val failure =
            assertThrows<Exception> {
                MangaServer
                    .start(
                        settings(
                            business,
                            mapOf(
                                "manga.sqlite.migration-locations" to locations,
                                "manga.scheduler-enabled" to "true",
                                "manga.port" to "0",
                            ),
                        ),
                    ).close()
            }
        assertTrue(generateSequence<Throwable>(failure) { it.cause }.any { it.message.orEmpty().contains(diagnostic, ignoreCase = true) })
    }

    private fun settings(
        business: Path,
        overrides: Map<String, String> = emptyMap(),
        base: ServerSettings = ServerSettings(),
    ): ServerSettings =
        base.with(
            mapOf(
                "manga.data-directory" to business.toString(),
                "manga.download-directory" to directory.resolve("test-downloads").toString(),
                "manga.runner-token" to "t".repeat(32),
                "manga.secrets-key" to TestServer.SECRETS_KEY,
                "manga.scheduler-delay-ms" to "60000",
            ) + overrides,
        )

    /** The composed components over [business], without the HTTP server or background work. */
    private fun open(
        business: Path,
        overrides: Map<String, String> = emptyMap(),
        base: ServerSettings = ServerSettings(),
    ): ApplicationComponents = ApplicationComponents(settings(business, overrides, base))

    private fun fixture(
        business: Path,
        locations: String,
        table: String = "flyway_schema_history",
        target: String? = null,
    ): Flyway {
        Files.createDirectories(business.resolve("data"))
        return Flyway
            .configure()
            // The same session options as the application, so opening it later does not rewrite the file header.
            .dataSource(
                "jdbc:sqlite:${business.resolve("data").resolve("business.sqlite").toUri()}?foreign_keys=on&journal_mode=WAL",
                null,
                null,
            ).locations(*locations.split(",").toTypedArray())
            .table(table)
            .apply { if (target != null) target(target) }
            .cleanDisabled(true)
            .load()
    }
}
