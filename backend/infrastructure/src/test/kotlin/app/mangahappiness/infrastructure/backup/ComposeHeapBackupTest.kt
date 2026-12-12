package app.mangahappiness.infrastructure.backup

import app.mangahappiness.domain.models.backup.BackupGroup
import app.mangahappiness.domain.models.backup.BackupOrigin
import app.mangahappiness.infrastructure.backup.sqlite.SqliteBackupDatabase
import app.mangahappiness.infrastructure.security.Argon2PasswordHasher
import app.mangahappiness.infrastructure.storage.PersistenceFixture
import app.mangahappiness.infrastructure.storage.WithPersistence
import app.mangahappiness.infrastructure.storage.exposed.BusinessPersistence
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.util.zip.ZipFile

/**
 * Runs in its own JVM with the Compose default heap (`-Xmx128m`, task `composeHeapTest`): creating
 * and opening a password backup with the default Argon2id parameters must fit, with sign-in hashes
 * sharing the same limiter.
 */
@Tag("compose-heap")
@WithPersistence
class ComposeHeapBackupTest {
    @TempDir lateinit var directory: Path

    @Test
    fun `a password backup is created and opened with the Compose heap`() {
        assertTrue(Runtime.getRuntime().maxMemory() <= 160L * 1024 * 1024, "run through composeHeapTest")
        val fixture =
            PersistenceFixture(directory.resolve("business.sqlite"), listOf(BusinessPersistence.MIGRATIONS, "classpath:db/backup-fixture"))
        val hasher = Argon2PasswordHasher()
        val archives = fixture.persistence.backupArchives(directory.resolve("backups"), hasher, "test")
        // A sign-in hash running at the same time waits for the derivation instead of adding to it.
        val signIn = Thread { repeat(3) { hasher.hash("password-$it") } }.also { it.start() }
        val backup = archives.create(BackupGroup.entries.toSet(), BackupOrigin.MANUAL, "senha forte")
        signIn.join()
        assertTrue(backup.encrypted)
        val body = directory.resolve("body.zip")
        BackupFileFormat(hasher).body(checkNotNull(archives.path(backup.id)), "senha forte", body)
        ZipFile(body.toFile()).use { zip ->
            assertEquals(
                setOf("business.sqlite", "sources.json", "secrets.json"),
                zip
                    .entries()
                    .toList()
                    .map { it.name }
                    .toSet(),
            )
            val database = directory.resolve("restored.sqlite")
            zip.getInputStream(zip.getEntry("business.sqlite")).use { Files.copy(it, database) }
            assertEquals(2L, SqliteBackupDatabase.rowCounts(database)["users"])
        }
    }
}
