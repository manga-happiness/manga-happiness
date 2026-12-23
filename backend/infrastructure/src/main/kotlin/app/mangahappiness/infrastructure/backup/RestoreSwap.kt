package app.mangahappiness.infrastructure.backup

import app.mangahappiness.application.models.RestoreReport
import app.mangahappiness.application.models.RestoreStep
import app.mangahappiness.infrastructure.storage.LocalChapterOutputStore
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.slf4j.LoggerFactory
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardCopyOption

/**
 * Swaps the business database at startup, before Flyway opens it, when an applied restore (or an
 * undo) left a complete marker in the restore folder. Every step can run again after an
 * interruption: the incoming copy replaces the database (with its `-wal`, `-shm` and journal files
 * removed), the incoming covers replace the covers folder when the marker says so, the outputs the
 * restore excluded are deleted from the download library only, the report is written and the marker
 * goes last. Without a marker nothing changes. The swapped database keeps
 * the sessions the restore left (those of accounts it removed, disabled or gave another password are
 * gone), and the key check is sealed again with the local key when the database opens.
 */
object RestoreSwap {
    const val MARKER = "apply.json"
    const val INCOMING = "incoming.sqlite"
    const val INCOMING_COVERS = "incoming-covers"
    const val REPORT = "report.json"
    private val logger = LoggerFactory.getLogger(RestoreSwap::class.java)
    private val json = Json { ignoreUnknownKeys = true }

    enum class Kind { RESTORE, UNDO }

    @Serializable
    private data class Marker(
        val kind: String,
        val deletions: List<String>,
        val report: String,
        val complete: Boolean,
        /** The covers folder is swapped too; markers from before covers were in backups have no such field. */
        val covers: Boolean = false,
    )

    /** The marker text for [kind]; it is complete by construction and written last. */
    fun marker(
        kind: Kind,
        deletions: List<String>,
        report: RestoreReport,
        covers: Boolean = false,
    ): String =
        json.encodeToString(
            Marker.serializer(),
            Marker(kind.name, deletions, RestoreSessionFile.encodeReport(report), complete = true, covers),
        )

    /**
     * Applies a pending swap of [database] and [covers] from [restoreDirectory]; [library] bounds the
     * outputs it may delete. [step] runs before each step (tests interrupt there). Returns true when a swap ran.
     */
    fun applyPending(
        restoreDirectory: Path,
        database: Path,
        library: Path,
        covers: Path = database.resolveSibling("library-covers"),
        step: (String) -> Unit = {},
    ): Boolean {
        val markerFile = restoreDirectory.resolve(MARKER)
        if (!Files.isRegularFile(markerFile, NOFOLLOW_LINKS)) return false
        val marker = runCatching { json.decodeFromString(Marker.serializer(), Files.readString(markerFile)) }.getOrNull()
        if (marker == null || !marker.complete) {
            logger.warn("Ignoring an incomplete restore marker; nothing was swapped")
            Files.deleteIfExists(markerFile)
            Files.deleteIfExists(restoreDirectory.resolve(INCOMING))
            FileBackupArchives.deleteTree(restoreDirectory.resolve(INCOMING_COVERS))
            return false
        }
        val incoming = restoreDirectory.resolve(INCOMING)
        step("swap")
        if (Files.isRegularFile(incoming, NOFOLLOW_LINKS)) {
            listOf("", "-wal", "-shm", "-journal").forEach { Files.deleteIfExists(database.resolveSibling("${database.fileName}$it")) }
            Files.createDirectories(database.parent)
            Files.move(incoming, database, StandardCopyOption.ATOMIC_MOVE)
        }
        step("covers")
        val incomingCovers = restoreDirectory.resolve(INCOMING_COVERS)
        // The incoming folder is still there while its swap did not finish, so it can run again.
        if (marker.covers && Files.isDirectory(incomingCovers, NOFOLLOW_LINKS)) {
            FileBackupArchives.deleteTree(covers)
            step("covers-move")
            Files.createDirectories(covers.toAbsolutePath().parent)
            Files.move(incomingCovers, covers, StandardCopyOption.ATOMIC_MOVE)
        }
        step("deletions")
        val root = library.toAbsolutePath().normalize()
        val outputs by lazy { LocalChapterOutputStore(root.parent) }
        marker.deletions.forEach { path ->
            val target = Path.of(path).toAbsolutePath().normalize()
            // Only final outputs of the download library, by the processor's layout, are ever deleted.
            if (target.startsWith(root) && target.parent?.parent == root && target.fileName.toString().startsWith("chapter-")) {
                val relative = root.parent.relativize(target).joinToString("/")
                runCatching {
                    outputs.removeRestoredOutput(
                        relative,
                    )
                }.onFailure { logger.warn("Could not delete a restored download output") }
            }
        }
        step("report")
        val report = RestoreSessionFile.decodeReport(marker.report)
        write(restoreDirectory.resolve(REPORT), RestoreSessionFile.encodeReport(report))
        val session = restoreDirectory.resolve(FileRestoreWorkspace.SESSION)
        if (Files.isRegularFile(session, NOFOLLOW_LINKS)) {
            val current = runCatching { RestoreSessionFile.decode(Files.readString(session)) }.getOrNull()
            if (current != null) write(session, RestoreSessionFile.encode(current.copy(step = RestoreStep.REPORT, report = report)))
        }
        if (marker.kind == Kind.RESTORE.name) {
            listOf(FileRestoreWorkspace.UPLOAD, FileRestoreWorkspace.PREPARED, "secrets.sealed", "sources.json").forEach {
                Files.deleteIfExists(restoreDirectory.resolve(it))
            }
            FileBackupArchives.deleteTree(restoreDirectory.resolve(FileRestoreWorkspace.PREPARED_COVERS))
        }
        step("marker")
        Files.deleteIfExists(markerFile)
        logger.info(
            "Business database {} at startup",
            if (marker.kind ==
                Kind.UNDO.name
            ) {
                "returned to its safety copy"
            } else {
                "restored from a backup"
            },
        )
        return true
    }

    private fun write(
        target: Path,
        text: String,
    ) {
        val partial = target.resolveSibling("${target.fileName}.partial")
        Files.writeString(partial, text)
        Files.move(partial, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
    }
}
