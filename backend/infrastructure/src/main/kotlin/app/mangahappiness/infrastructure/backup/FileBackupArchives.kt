package app.mangahappiness.infrastructure.backup

import app.mangahappiness.application.BackupArchives
import app.mangahappiness.application.BackupFailure
import app.mangahappiness.application.models.BackupFileContent
import app.mangahappiness.application.models.BackupSourceReference
import app.mangahappiness.domain.models.backup.BackupGroup
import app.mangahappiness.domain.models.backup.BackupOrigin
import app.mangahappiness.domain.models.backup.StoredBackup
import app.mangahappiness.infrastructure.backup.sqlite.SqliteBackupSnapshot
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import org.slf4j.LoggerFactory
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.security.SecureRandom
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.io.path.name

/**
 * Backups as `.mhbackup` files in [directory]. A backup is built in a private work folder (snapshot,
 * `sources.json`, `secrets.json`, the chosen covers, the ZIP body), written as a partial file and moved into place
 * atomically; the work folder is removed in every case. Logs carry ids and codes, never content.
 */
class FileBackupArchives internal constructor(
    private val directory: Path,
    private val snapshots: SqliteBackupSnapshot,
    private val format: BackupFileFormat,
    private val applicationVersion: String,
    private val now: () -> Long,
    private val usableSpace: (Path) -> Long,
    private val covers: BackupCoverFiles,
) : BackupArchives {
    private val logger = LoggerFactory.getLogger(FileBackupArchives::class.java)
    private val random = SecureRandom()

    init {
        Files.createDirectories(directory)
        sweep()
    }

    @Synchronized
    override fun create(
        groups: Set<BackupGroup>,
        origin: BackupOrigin,
        password: String?,
    ): StoredBackup {
        val estimate = snapshots.liveBytes() + if (BackupGroup.COVERS in groups) covers.bytes() else 0
        if (usableSpace(directory) < estimate * SPACE_FACTOR) throw BackupFailure(BackupFailure.INSUFFICIENT_SPACE)
        val createdAt = now()
        val id = name(createdAt, origin)
        val work = Files.createDirectory(directory.resolve("$WORK_PREFIX${hex(8)}"))
        val partial = directory.resolve("$id$PARTIAL")
        try {
            val database = work.resolve(DATABASE_ENTRY)
            val snapshot = snapshots.snapshot(database, groups)
            // Covers are read after the snapshot: one that is gone or changed since leaves the backup with its row.
            val images = work.resolve("covers")
            snapshots.dropCovers(database, snapshot.covers - covers.gather(snapshot.covers, images).toSet())
            val body = work.resolve("body.zip")
            ZipOutputStream(Files.newOutputStream(body).buffered()).use { zip ->
                zip.putNextEntry(ZipEntry(DATABASE_ENTRY))
                Files.newInputStream(database).use { it.copyTo(zip) }
                zip.closeEntry()
                zip.putNextEntry(ZipEntry(SOURCES_ENTRY))
                zip.write(
                    JSON
                        .encodeToString(
                            ListSerializer(SourceEntry.serializer()),
                            snapshot.sources.map(SourceEntry::of),
                        ).encodeToByteArray(),
                )
                zip.closeEntry()
                if (BackupGroup.SECRETS in groups) {
                    zip.putNextEntry(ZipEntry(SECRETS_ENTRY))
                    val secrets = snapshot.secrets.map { SecretEntry(it.label, it.value) }
                    zip.write(JSON.encodeToString(ListSerializer(SecretEntry.serializer()), secrets).encodeToByteArray())
                    zip.closeEntry()
                }
                covers.write(zip, images)
            }
            val header =
                BackupHeader(
                    applicationVersion = applicationVersion,
                    schemaVersion = snapshot.schemaVersion,
                    createdAt = createdAt,
                    origin = origin.name,
                    groups = BackupGroup.entries.filter(groups::contains).map { it.id },
                    encrypted = password != null,
                )
            format.write(partial, header, body, password)
            val target = directory.resolve("$id${BackupFileFormat.EXTENSION}")
            Files.move(partial, target, StandardCopyOption.ATOMIC_MOVE)
            logger.info("Backup {} created ({} groups, encrypted: {})", id, groups.size, password != null)
            return checkNotNull(find(target.name))
        } catch (failure: Throwable) {
            Files.deleteIfExists(partial)
            logger.warn("Backup failed: {}", (failure as? BackupFailure)?.code ?: failure.javaClass.simpleName)
            throw failure
        } finally {
            deleteTree(work)
        }
    }

    override fun coversBytes(): Long = covers.bytes()

    override fun list(): List<StoredBackup> =
        Files
            .list(directory)
            .use { files ->
                files
                    .filter { valid(it.name) && Files.isRegularFile(it, LinkOption.NOFOLLOW_LINKS) }
                    .toList()
            }.mapNotNull(::read)
            .sortedWith(compareByDescending<StoredBackup> { it.createdAt }.thenByDescending { it.id })

    override fun find(id: String): StoredBackup? = path(id)?.let(::read)

    override fun open(id: String): BackupFileContent? {
        val file = path(id) ?: return null
        return BackupFileContent(id, Files.size(file), Files.newInputStream(file))
    }

    override fun delete(id: String): Boolean {
        val file = path(id) ?: return false
        return Files.deleteIfExists(file).also { if (it) logger.info("Backup {} deleted", id) }
    }

    /** The file of [id] when it is a regular backup file directly in the folder; never follows links. */
    fun path(id: String): Path? {
        if (!valid(id)) return null
        val file = directory.resolve(id)
        if (file.parent != directory || !Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) return null
        return file
    }

    private fun read(file: Path): StoredBackup? =
        try {
            val header = format.header(file)
            StoredBackup(
                id = file.name,
                createdAt = header.createdAt,
                origin = BackupOrigin.valueOf(header.origin),
                groups = header.groups.mapNotNullTo(mutableSetOf(), BackupGroup::fromId),
                bytes = Files.size(file),
                encrypted = header.encrypted,
            )
        } catch (_: BackupFailure) {
            null
        } catch (_: IllegalArgumentException) {
            null
        } catch (_: IOException) {
            null
        }

    /** Removes work folders and partial files a stopped process left behind. */
    private fun sweep() {
        Files.list(directory).use { files -> files.toList() }.forEach { file ->
            if (file.name.startsWith(WORK_PREFIX) && Files.isDirectory(file, LinkOption.NOFOLLOW_LINKS)) deleteTree(file)
            if (file.name.endsWith(PARTIAL) && Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) Files.deleteIfExists(file)
        }
    }

    private fun name(
        at: Long,
        origin: BackupOrigin,
    ): String = "manga-happiness-${STAMP.format(Instant.ofEpochMilli(at))}-${origin.name.lowercase()}-${hex(4)}"

    private fun hex(bytes: Int): String = ByteArray(bytes).also(random::nextBytes).joinToString("") { "%02x".format(it) }

    @Serializable
    private data class SourceEntry(
        val sourceId: String,
        val repositoryId: String?,
        val repositoryUrl: String?,
        val originKind: String,
        val version: String,
        val hash: String,
    ) {
        companion object {
            fun of(value: BackupSourceReference) =
                SourceEntry(value.sourceId, value.repositoryId, value.repositoryUrl, value.originKind, value.version, value.hash)
        }
    }

    @Serializable
    private data class SecretEntry(
        val label: String,
        val value: String,
    ) {
        override fun toString(): String = "SecretEntry($label)"
    }

    companion object {
        const val DATABASE_ENTRY = "business.sqlite"
        const val SOURCES_ENTRY = "sources.json"
        const val SECRETS_ENTRY = "secrets.json"
        private const val PARTIAL = ".partial"
        private const val WORK_PREFIX = ".work-"
        private const val SPACE_FACTOR = 3
        private val NAME = Regex("""manga-happiness-\d{8}-\d{6}-(?:manual|automatic)-[0-9a-f]{8}\.mhbackup""")
        private val STAMP: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss").withZone(ZoneOffset.UTC)
        private val JSON = Json { encodeDefaults = true }

        fun valid(id: String): Boolean = NAME.matches(id)

        /** Deletes [root] and what it holds without following links. */
        fun deleteTree(root: Path) {
            if (!Files.exists(root, LinkOption.NOFOLLOW_LINKS)) return
            Files.walk(root).use { paths -> paths.sorted(Comparator.reverseOrder()).toList() }.forEach { Files.deleteIfExists(it) }
        }
    }
}
