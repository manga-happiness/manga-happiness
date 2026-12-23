package app.mangahappiness.infrastructure.backup

import app.mangahappiness.application.BackupFailure
import app.mangahappiness.application.RepositoryHeader
import app.mangahappiness.application.RestoreWorkspace
import app.mangahappiness.application.models.BackupSourceReference
import app.mangahappiness.application.models.RestoreAccount
import app.mangahappiness.application.models.RestoreFileHeader
import app.mangahappiness.application.models.RestoreImpact
import app.mangahappiness.application.models.RestoreOptions
import app.mangahappiness.application.models.RestoreOutput
import app.mangahappiness.application.models.RestorePlan
import app.mangahappiness.application.models.RestorePreparation
import app.mangahappiness.application.models.RestoreReport
import app.mangahappiness.application.models.RestoreSession
import app.mangahappiness.application.models.RestoreStep
import app.mangahappiness.application.models.RestoreWork
import app.mangahappiness.application.models.ScannedOutput
import app.mangahappiness.application.models.StagedImportItem
import app.mangahappiness.domain.models.backup.BackupGroup
import app.mangahappiness.domain.models.download.OutputFormat
import app.mangahappiness.domain.services.OutputLayoutBusinessService
import app.mangahappiness.infrastructure.backup.sqlite.SqliteGroupMerge
import app.mangahappiness.infrastructure.backup.sqlite.SqliteRestoreDatabase
import app.mangahappiness.infrastructure.security.SecretCipher
import app.mangahappiness.infrastructure.storage.ChapterOutputFiles
import app.mangahappiness.infrastructure.storage.ComicInfoEntry
import app.mangahappiness.infrastructure.storage.ExpectedOutput
import app.mangahappiness.infrastructure.storage.LocalChapterImportFiles
import app.mangahappiness.infrastructure.storage.ManifestIdentity
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import org.slf4j.LoggerFactory
import java.io.IOException
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.util.UUID
import java.util.zip.ZipException
import java.util.zip.ZipFile
import kotlin.io.path.name

/**
 * The restore work folder ([directory]): `session.json`, the uploaded file, the prepared copy, the
 * backup's secrets sealed with the local key, its covers, the safety copy, the completion marker and the last
 * report. One session at a time; nothing outside this folder changes before [apply], which only reads
 * the live database (the safety copy) and writes inside the folder. [RestoreSwap] does the rest at
 * the next start.
 */
class FileRestoreWorkspace internal constructor(
    private val directory: Path,
    private val downloadDirectory: Path,
    private val imports: LocalChapterImportFiles,
    private val format: BackupFileFormat,
    private val database: SqliteRestoreDatabase,
    private val cipher: SecretCipher,
    private val now: () -> Long,
    private val covers: BackupCoverFiles,
) : RestoreWorkspace {
    private val logger = LoggerFactory.getLogger(FileRestoreWorkspace::class.java)
    private val library: Path = downloadDirectory.resolve("library")

    init {
        Files.createDirectories(directory)
    }

    @Synchronized
    override fun session(): RestoreSession? {
        val file = directory.resolve(SESSION)
        if (!Files.isRegularFile(file, NOFOLLOW_LINKS)) return null
        return RestoreSessionFile.decode(Files.readString(file))
    }

    @Synchronized
    override fun save(session: RestoreSession) {
        write(directory.resolve(SESSION), RestoreSessionFile.encode(session))
    }

    @Synchronized
    override fun begin(
        id: String,
        keepDownloads: Boolean,
        createdAt: Long,
    ): RestoreSession {
        val current = session()
        if (current != null && current.step != RestoreStep.REPORT) throw BackupFailure(BackupFailure.RESTORE_IN_PROGRESS)
        if (Files.exists(directory.resolve(RestoreSwap.MARKER))) throw BackupFailure(BackupFailure.RESTORE_IN_PROGRESS)
        clearSessionFiles()
        return RestoreSession(id, RestoreStep.FILE, keepDownloads, createdAt).also(::save)
    }

    @Synchronized
    override fun receive(
        input: InputStream,
        maxBytes: Long,
    ): RestoreFileHeader {
        val upload = directory.resolve(UPLOAD)
        val partial = directory.resolve("$UPLOAD.partial")
        try {
            Files.newOutputStream(partial).use { output ->
                val buffer = ByteArray(BUFFER)
                var total = 0L
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    total += read
                    if (total > maxBytes) throw BackupFailure(BackupFailure.INVALID_FILE)
                    output.write(buffer, 0, read)
                }
            }
            val header = format.header(partial)
            Files.move(partial, upload, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
            return RestoreFileHeader(
                header.createdAt,
                header.origin,
                header.groups,
                header.encrypted,
                header.applicationVersion,
                header.schemaVersion,
            )
        } finally {
            Files.deleteIfExists(partial)
        }
    }

    @Synchronized
    override fun prepare(
        password: String?,
        restorerId: String?,
    ): RestorePreparation {
        val upload = directory.resolve(UPLOAD)
        if (!Files.isRegularFile(upload, NOFOLLOW_LINKS)) throw BackupFailure(BackupFailure.RESTORE_INVALID_STEP)
        val body = directory.resolve("body.zip")
        val prepared = directory.resolve(PREPARED)
        try {
            format.body(upload, password, body)
            Files.deleteIfExists(prepared)
            val groups = groups(format.header(upload).groups)
            val (sources, secrets) = extract(body, prepared, BackupGroup.COVERS in groups)
            database.migrate(prepared)
            if (BackupGroup.COVERS in groups) {
                try {
                    ZipFile(body.toFile()).use { covers.extract(it, database.covers(prepared), directory.resolve(PREPARED_COVERS)) }
                } catch (_: ZipException) {
                    throw BackupFailure(BackupFailure.CORRUPTED)
                }
            }
            write(
                directory.resolve(SECRETS),
                cipher.encrypt(JSON.encodeToString(ListSerializer(SecretEntry.serializer()), secrets), SECRETS_CONTEXT),
            )
            Files.writeString(directory.resolve(SOURCES), JSON.encodeToString(ListSerializer(SourceEntry.serializer()), sources))
            return database.analyse(
                prepared,
                sources.map(SourceEntry::domain),
                secrets.map { BackupSecret(it.label, it.value) },
                groups,
                restorerId,
            )
        } catch (failure: Throwable) {
            Files.deleteIfExists(prepared)
            FileBackupArchives.deleteTree(directory.resolve(PREPARED_COVERS))
            throw failure
        } finally {
            Files.deleteIfExists(body)
        }
    }

    @Synchronized
    override fun impact(
        groups: Set<String>,
        options: RestoreOptions,
        account: RestoreAccount?,
    ): RestoreImpact {
        val prepared = directory.resolve(PREPARED)
        if (!Files.isRegularFile(prepared, NOFOLLOW_LINKS)) throw BackupFailure(BackupFailure.RESTORE_INVALID_STEP)
        val (impact, administrator) = database.impact(prepared, groups(groups), kept(account, options, groups))
        return impact.copy(administrator = administrator)
    }

    /** The account the merge keeps: the restorer's, when the file lacks it, they chose to keep it and no account of the file has its name. */
    private fun kept(
        account: RestoreAccount?,
        options: RestoreOptions,
        groups: Collection<String>,
    ): SqliteGroupMerge.Account? {
        if (account == null || account.inFile || account.conflict || !options.keepAccount) return null
        return SqliteGroupMerge.Account(account.publicId, groups(options.keptAccountGroups.filter { it in groups }))
    }

    private fun groups(ids: Collection<String>): Set<BackupGroup> = ids.mapNotNullTo(mutableSetOf()) { BackupGroup.fromId(it) }

    override fun repositoryHeaders(url: String): List<RepositoryHeader> {
        val value = secrets().firstOrNull { it.label == "repository-headers:$url" }?.value ?: return emptyList()
        return try {
            (Json.parseToJsonElement(value) as? JsonArray).orEmpty().map { header ->
                val fields = header.jsonObject
                RepositoryHeader(
                    fields["name"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                    fields["value"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                )
            }
        } catch (_: IllegalArgumentException) {
            emptyList()
        }
    }

    override fun outputs(): List<ScannedOutput> = scan().values.map { it.scanned }

    override fun stage(jobId: String): Pair<String, StagedImportItem>? {
        val found = scan()[jobId] ?: return null
        val sessionId = UUID.randomUUID().toString()
        // Placed through the import's own path encoding, so the item is listed under the output's name.
        val name = found.path.name
        if (found.cbz) {
            Files.copy(found.path, imports.uploadPath(sessionId, name), NOFOLLOW_LINKS)
        } else {
            Files.createDirectories(imports.uploadPath(sessionId, name))
            Files.list(found.path).use { files -> files.toList() }.forEach { file ->
                if (Files.isRegularFile(file, NOFOLLOW_LINKS) &&
                    file.name != MANIFEST
                ) {
                    Files.copy(file, imports.uploadPath(sessionId, "$name/${file.name}"), NOFOLLOW_LINKS)
                }
            }
        }
        val item = imports.items(sessionId).firstOrNull() ?: return null.also { imports.discard(sessionId) }
        return sessionId to item
    }

    override fun unstage(sessionId: String) {
        runCatching { imports.discard(sessionId) }
    }

    @Synchronized
    override fun apply(plan: RestorePlan): RestoreReport {
        val prepared = directory.resolve(PREPARED)
        if (!Files.isRegularFile(prepared, NOFOLLOW_LINKS)) throw BackupFailure(BackupFailure.RESTORE_INVALID_STEP)
        val scanned = scan()
        val safety = directory.resolve(SAFETY)
        val incoming = directory.resolve(RestoreSwap.INCOMING)
        val partial = directory.resolve("${RestoreSwap.INCOMING}.partial")
        val withCovers = BackupGroup.COVERS in groups(plan.groups)
        val preparedCovers = directory.resolve(PREPARED_COVERS)
        val incomingCovers = directory.resolve(RestoreSwap.INCOMING_COVERS)
        // An application interrupted before its marker left the covers already set aside.
        if (withCovers) returnCovers(incomingCovers, preparedCovers)
        if (withCovers && !Files.isDirectory(preparedCovers, NOFOLLOW_LINKS)) throw BackupFailure(BackupFailure.RESTORE_INVALID_STEP)
        try {
            database.safetyCopy(safety)
            covers.copyTo(directory.resolve(SAFETY_COVERS))
            Files.copy(safety, partial, StandardCopyOption.REPLACE_EXISTING)
            val works = plan.works.associateBy { it.libraryId }
            val kept =
                (plan.linked + plan.adopted).mapNotNull { output ->
                    val found = scanned[output.jobId] ?: return@mapNotNull null
                    val work = works[output.libraryId] ?: return@mapNotNull null
                    kept(found, work, checkNotNull(output.targetChapterId))
                } +
                    plan.reassigned.map { (job, adopted) ->
                        val output = adopted.output
                        SqliteRestoreDatabase.KeptOutput(
                            job.id,
                            checkNotNull(job.libraryId),
                            job.sourceId,
                            job.mangaId,
                            job.chapterId,
                            output.path,
                            OutputFormat.of(job.options.saveAsCbz),
                            output.outputFileCount,
                            output.bytes,
                            job.chapterNumber,
                            job.mangaTitle,
                            job.chapterName,
                            now(),
                        )
                    }
            val finalised =
                database.finalise(
                    partial,
                    prepared,
                    SqliteRestoreDatabase.Finalisation(
                        groups = groups(plan.groups),
                        account = kept(plan.account, plan.options, plan.groups),
                        removedWorks = plan.works.filter { !it.selected }.map { it.libraryId },
                        replacements =
                            plan.works.filter { it.selected && it.replacement != null }.associate {
                                it.libraryId to
                                    it.replacement!!
                            },
                        downloads = plan.downloads,
                        kept = kept,
                        secrets = secrets(),
                        keepSecrets = plan.options.keepSecrets,
                        listedSources = plan.listedSources.takeIf { plan.options.uninstallUnlisted },
                    ),
                )
            Files.move(partial, incoming, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
            val report =
                plan.report.copy(
                    unmatchedProgress = finalised.unmatched,
                    removed = finalised.impact.removed,
                    sessionsEnded = finalised.impact.sessionsEnding,
                    sourcesUninstalled = finalised.uninstalled,
                    serverDefaultsDiscarded = finalised.impact.serverDefaultsDiscarded,
                    personalDefaultsDiscarded = finalised.impact.personalDefaultsDiscarded,
                )
            val deletions = (plan.deletions + finalised.superseded).distinct().mapNotNull { scanned[it]?.path?.toString() }
            if (withCovers) Files.move(preparedCovers, incomingCovers, StandardCopyOption.ATOMIC_MOVE)
            write(directory.resolve(RestoreSwap.MARKER), RestoreSwap.marker(RestoreSwap.Kind.RESTORE, deletions, report, withCovers))
            logger.info(
                "Restore prepared: {} works, {} downloads kept, {} to delete",
                plan.works.count { it.selected },
                kept.size,
                deletions.size,
            )
            return report
        } catch (failure: Throwable) {
            Files.deleteIfExists(partial)
            Files.deleteIfExists(incoming)
            if (withCovers) returnCovers(incomingCovers, preparedCovers)
            throw failure
        }
    }

    /** Puts covers set aside for a swap that never started back with the prepared copy; nothing when there are none. */
    private fun returnCovers(
        incoming: Path,
        prepared: Path,
    ) {
        if (!Files.isDirectory(incoming, NOFOLLOW_LINKS)) return
        if (Files.isDirectory(prepared, NOFOLLOW_LINKS)) {
            FileBackupArchives.deleteTree(incoming)
        } else {
            Files.move(incoming, prepared, StandardCopyOption.ATOMIC_MOVE)
        }
    }

    @Synchronized
    override fun discard() {
        clearSessionFiles()
        Files.deleteIfExists(directory.resolve(SESSION))
    }

    override fun undoAvailable(): Boolean =
        Files.isRegularFile(directory.resolve(SAFETY), NOFOLLOW_LINKS) && Files.notExists(directory.resolve(RestoreSwap.MARKER))

    @Synchronized
    override fun requestUndo() {
        if (!undoAvailable()) throw BackupFailure(BackupFailure.UNDO_UNAVAILABLE)
        val previous = report()
        // A safety copy from before covers were kept in it returns only the database.
        val safetyCovers = directory.resolve(SAFETY_COVERS)
        val withCovers = Files.isDirectory(safetyCovers, NOFOLLOW_LINKS)
        if (withCovers) {
            val incoming = directory.resolve(RestoreSwap.INCOMING_COVERS)
            FileBackupArchives.deleteTree(incoming)
            Files.move(safetyCovers, incoming, StandardCopyOption.ATOMIC_MOVE)
        }
        Files.move(
            directory.resolve(SAFETY),
            directory.resolve(RestoreSwap.INCOMING),
            StandardCopyOption.REPLACE_EXISTING,
            StandardCopyOption.ATOMIC_MOVE,
        )
        val report =
            (previous ?: RestoreReport(now(), emptyList(), emptyList(), emptyList(), emptyList(), emptyList(), 0, 0, emptyList()))
                .copy(appliedAt = now(), undone = true)
        write(directory.resolve(RestoreSwap.MARKER), RestoreSwap.marker(RestoreSwap.Kind.UNDO, emptyList(), report, withCovers))
    }

    override fun report(): RestoreReport? {
        val file = directory.resolve(RestoreSwap.REPORT)
        if (!Files.isRegularFile(file, NOFOLLOW_LINKS)) return null
        return runCatching { RestoreSessionFile.decodeReport(Files.readString(file)) }.getOrNull()
    }

    private class Found(
        val scanned: ScannedOutput,
        val path: Path,
        val cbz: Boolean,
        val manifest: JsonObject,
        val modifiedAt: Long,
    )

    /**
     * Every platform output in the work folders of `library/`, by the downloaded chapter its manifest names
     * (`downloadId`); links are never followed. Two outputs
     * naming the same downloaded chapter (a folder and its CBZ, which a container conversion whose
     * recovery kept both can leave) resolve to the one that validates against its own manifest; when
     * both or neither do, to the first by name (the folder before its `.cbz`).
     */
    private fun scan(): Map<String, Found> {
        if (!Files.isDirectory(library, NOFOLLOW_LINKS) || Files.isSymbolicLink(library)) return emptyMap()
        val found = mutableMapOf<String, Found>()
        Files.list(library).use { works -> works.toList() }.forEach { work ->
            if (!OutputLayoutBusinessService.isFolder(work.name) || !Files.isDirectory(work, NOFOLLOW_LINKS)) return@forEach
            Files.list(work).use { entries -> entries.toList() }.sorted().forEach entry@{ entry ->
                if (!OutputLayoutBusinessService.isOutput(entry.name) || Files.isSymbolicLink(entry)) return@entry
                val cbz = entry.name.endsWith(".cbz") && Files.isRegularFile(entry, NOFOLLOW_LINKS)
                if (!cbz && !Files.isDirectory(entry, NOFOLLOW_LINKS)) return@entry
                val manifest = manifest(entry, cbz) ?: return@entry
                val jobId = ManifestIdentity.downloadId(manifest)?.takeIf { JOB_ID.matches(it) } ?: return@entry
                if (!entry.name.removeSuffix(".cbz").endsWith("-$jobId")) return@entry
                val chapter = manifest["chapter"] as? JsonObject

                fun text(name: String) =
                    chapter
                        ?.get(name)
                        ?.jsonPrimitive
                        ?.contentOrNull
                        ?.takeIf { it.isNotBlank() }
                val candidate =
                    Found(
                        ScannedOutput(jobId, entry.name, text("sourceId"), text("mangaId"), text("chapterId"), text("number"), text("key")),
                        entry.toAbsolutePath().normalize(),
                        cbz,
                        manifest,
                        runCatching { Files.getLastModifiedTime(entry, NOFOLLOW_LINKS).toMillis() }.getOrDefault(0L),
                    )
                val previous = found[jobId]
                found[jobId] = if (previous == null || (!validates(previous) && validates(candidate))) candidate else previous
            }
        }
        return found
    }

    /**
     * Whether [found] validates against its own manifest, as at promotion: the identity it records
     * (any identity agrees with a manifest without one), its container and every listed file.
     */
    private fun validates(found: Found): Boolean {
        val identity = ManifestIdentity.read(found.manifest) ?: ManifestIdentity.Identity("", "", "", null)
        return runCatching {
            ChapterOutputFiles(downloadDirectory).validate(found.path, ExpectedOutput(found.scanned.jobId, identity, found.cbz))
        }.isSuccess
    }

    private fun manifest(
        entry: Path,
        cbz: Boolean,
    ): JsonObject? {
        val bytes =
            try {
                if (cbz) {
                    ZipFile(entry.toFile()).use { zip ->
                        val item = zip.getEntry(MANIFEST) ?: return null
                        zip.getInputStream(item).use { it.readNBytes(MANIFEST_LIMIT + 1) }
                    }
                } else {
                    val file = entry.resolve(MANIFEST)
                    if (!Files.isRegularFile(file, NOFOLLOW_LINKS)) return null
                    Files.newInputStream(file, NOFOLLOW_LINKS).use { it.readNBytes(MANIFEST_LIMIT + 1) }
                }
            } catch (_: ZipException) {
                return null
            } catch (_: IOException) {
                return null
            }
        if (bytes.size > MANIFEST_LIMIT) return null
        return runCatching {
            Json.parseToJsonElement(bytes.decodeToString()).jsonObject.takeIf {
                it["version"]?.jsonPrimitive?.intOrNull == 1 && ComicInfoEntry.verify(entry, cbz, ComicInfoEntry.declared(it))
            }
        }.getOrNull()
    }

    /**
     * An output that may stay as the downloaded chapter of [chapterId] of [work], described by its
     * manifest and its place, without rewriting files.
     */
    private fun kept(
        found: Found,
        work: RestoreWork,
        chapterId: String,
    ): SqliteRestoreDatabase.KeptOutput {
        val manifest = found.manifest
        val chapter = work.chapters.first { it.chapterId == chapterId }
        val files = (manifest["files"] as? JsonArray).orEmpty().map { it.jsonObject }
        return SqliteRestoreDatabase.KeptOutput(
            found.scanned.jobId,
            work.libraryId,
            checkNotNull(work.sourceId),
            checkNotNull(work.mangaId),
            chapter.chapterId,
            "library/${found.path.parent.name}/${found.path.name}",
            OutputFormat.of(found.cbz),
            manifest["outputFileCount"]?.jsonPrimitive?.intOrNull ?: files.size,
            files.sumOf { it["bytes"]?.jsonPrimitive?.longOrNull ?: 0 },
            chapter.numberCanonical,
            work.title,
            chapter.name,
            found.modifiedAt,
        )
    }

    /**
     * Reads the ZIP body into [prepared], `sources.json` and `secrets.json`; anything else is refused,
     * except the covers of a file that declares them ([withCovers]), checked later against their rows.
     */
    private fun extract(
        body: Path,
        prepared: Path,
        withCovers: Boolean,
    ): Pair<List<SourceEntry>, List<SecretEntry>> {
        var sources = emptyList<SourceEntry>()
        var secrets = emptyList<SecretEntry>()
        var database = false
        try {
            ZipFile(body.toFile()).use { zip ->
                val all = zip.entries().toList()
                val entries = if (withCovers) all.filterNot { it.name.startsWith(BackupCoverFiles.PREFIX) } else all
                if (entries.size > 3 ||
                    entries.any { it.name !in ENTRIES || it.isDirectory }
                ) {
                    throw BackupFailure(BackupFailure.INVALID_FILE)
                }
                for (entry in entries) {
                    zip.getInputStream(entry).use { input ->
                        when (entry.name) {
                            FileBackupArchives.DATABASE_ENTRY -> {
                                Files.copy(input, prepared)
                                database = true
                            }

                            FileBackupArchives.SOURCES_ENTRY -> {
                                sources = JSON.decodeFromString(ListSerializer(SourceEntry.serializer()), bounded(input))
                            }

                            FileBackupArchives.SECRETS_ENTRY -> {
                                secrets = JSON.decodeFromString(ListSerializer(SecretEntry.serializer()), bounded(input))
                            }
                        }
                    }
                }
            }
        } catch (_: ZipException) {
            throw BackupFailure(BackupFailure.CORRUPTED)
        } catch (_: SerializationException) {
            throw BackupFailure(BackupFailure.INVALID_FILE)
        } catch (_: IllegalArgumentException) {
            throw BackupFailure(BackupFailure.INVALID_FILE)
        }
        if (!database) throw BackupFailure(BackupFailure.INVALID_FILE)
        return sources to secrets
    }

    private fun bounded(input: InputStream): String {
        val bytes = input.readNBytes(JSON_LIMIT + 1)
        if (bytes.size > JSON_LIMIT) throw BackupFailure(BackupFailure.INVALID_FILE)
        return bytes.decodeToString()
    }

    private fun secrets(): List<BackupSecret> {
        val file = directory.resolve(SECRETS)
        if (!Files.isRegularFile(file, NOFOLLOW_LINKS)) return emptyList()
        val text = cipher.decrypt(Files.readString(file), SECRETS_CONTEXT)
        return JSON.decodeFromString(ListSerializer(SecretEntry.serializer()), text).map { BackupSecret(it.label, it.value) }
    }

    /** Removes the files of a session; the safety copy, a pending marker and the last report stay. */
    private fun clearSessionFiles() {
        listOf(UPLOAD, "$UPLOAD.partial", "body.zip", PREPARED, SECRETS, SOURCES).forEach { Files.deleteIfExists(directory.resolve(it)) }
        FileBackupArchives.deleteTree(directory.resolve(PREPARED_COVERS))
    }

    private fun write(
        target: Path,
        text: String,
    ) {
        val partial = target.resolveSibling("${target.fileName}.partial")
        Files.writeString(partial, text)
        Files.move(partial, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
    }

    @Serializable
    private data class SourceEntry(
        val sourceId: String,
        val repositoryId: String? = null,
        val repositoryUrl: String? = null,
        val originKind: String,
        val version: String,
        val hash: String,
    ) {
        fun domain() = BackupSourceReference(sourceId, repositoryId, repositoryUrl, originKind, version, hash)
    }

    @Serializable
    private data class SecretEntry(
        val label: String,
        val value: String,
    ) {
        override fun toString(): String = "SecretEntry($label)"
    }

    companion object {
        const val SESSION = "session.json"
        const val UPLOAD = "upload.mhbackup"
        const val PREPARED = "prepared.sqlite"
        const val SAFETY = "safety.sqlite"

        /** The covers of the file, checked, until the restore is applied. */
        const val PREPARED_COVERS = "prepared-covers"

        /** The covers of the safety copy, as links to the stored files. */
        const val SAFETY_COVERS = "safety-covers"
        private const val SECRETS = "secrets.sealed"
        private const val SOURCES = "sources.json"
        private const val SECRETS_CONTEXT = "restore:secrets"
        private const val MANIFEST = "manifest.json"
        private const val MANIFEST_LIMIT = 32 * 1024 * 1024
        private const val JSON_LIMIT = 64 * 1024 * 1024
        private const val BUFFER = 64 * 1024
        private val JOB_ID = Regex("[A-Za-z0-9-]{1,128}")
        private val ENTRIES = setOf(FileBackupArchives.DATABASE_ENTRY, FileBackupArchives.SOURCES_ENTRY, FileBackupArchives.SECRETS_ENTRY)
        private val JSON = Json { ignoreUnknownKeys = true }
    }
}
