package app.mangahappiness.infrastructure.backup.sqlite

import app.mangahappiness.application.BackupFailure
import app.mangahappiness.application.models.BackupSourceReference
import app.mangahappiness.application.models.RestoreAccount
import app.mangahappiness.application.models.RestoreChapterRef
import app.mangahappiness.application.models.RestoreImpact
import app.mangahappiness.application.models.RestoreJobRecord
import app.mangahappiness.application.models.RestoreLiveWork
import app.mangahappiness.application.models.RestorePreparation
import app.mangahappiness.application.models.RestoreWork
import app.mangahappiness.domain.models.backup.BackupGroup
import app.mangahappiness.domain.models.catalog.ChapterNumber
import app.mangahappiness.domain.models.catalog.Manga
import app.mangahappiness.domain.models.download.DownloadOrigin
import app.mangahappiness.domain.models.download.OutputFormat
import app.mangahappiness.domain.models.library.WorkTitle
import app.mangahappiness.domain.models.library.WorkTitleOrigin
import app.mangahappiness.domain.services.WorkTitleBusinessService
import app.mangahappiness.infrastructure.backup.BackupCover
import app.mangahappiness.infrastructure.backup.BackupSecret
import app.mangahappiness.infrastructure.security.SecretCipher
import app.mangahappiness.infrastructure.storage.CatalogJson
import app.mangahappiness.infrastructure.storage.exposed.BusinessTables
import app.mangahappiness.infrastructure.storage.exposed.SchemaMappingValidator
import app.mangahappiness.infrastructure.storage.exposed.adapters.hasSourceCover
import org.flywaydb.core.Flyway
import org.flywaydb.core.api.FlywayException
import org.flywaydb.core.api.MigrationVersion
import org.jetbrains.exposed.v1.core.DatabaseConfig
import org.jetbrains.exposed.v1.jdbc.Database
import java.nio.file.Files
import java.nio.file.Path
import java.sql.Connection
import java.sql.SQLException
import java.util.UUID
import javax.sql.DataSource

/**
 * The database side of a restore, on copies only: checking and migrating the prepared copy in
 * isolation, analysing it against a snapshot of the live database, simulating and building the
 * restored database from the safety copy of the live one (the groups of the file replaced by
 * identity, works, progress, downloads, secrets under the local key, sessions) and taking that
 * safety copy. Flyway and the mapping check run against the copy with the server's own
 * configuration, so the copy reaches exactly the schema the server expects.
 */
internal class SqliteRestoreDatabase(
    private val live: DataSource,
    private val flyway: Flyway,
    private val cipher: SecretCipher,
    private val now: () -> Long,
) {
    /**
     * Brings [copy] to the running schema: a newer copy is `BACKUP_NEWER_SCHEMA`, a copy without a
     * history or with one this server cannot validate (from before the baseline) is
     * `BACKUP_UNSUPPORTED_SCHEMA`; an older one is migrated. The live database is never opened.
     */
    fun migrate(copy: Path) {
        val version =
            SqliteBackupDatabase.open(copy).use(SqliteBackupDatabase::schemaVersion)
                ?: throw BackupFailure(BackupFailure.UNSUPPORTED_SCHEMA)
        val current = flyway.info().current()?.version ?: throw BackupFailure(BackupFailure.UNSUPPORTED_SCHEMA)
        val copied =
            try {
                MigrationVersion.fromVersion(version)
            } catch (_: FlywayException) {
                throw BackupFailure(BackupFailure.UNSUPPORTED_SCHEMA)
            }
        if (copied > current) throw BackupFailure(BackupFailure.NEWER_SCHEMA)
        val url = "jdbc:sqlite:${copy.toAbsolutePath()}?foreign_keys=on"
        try {
            Flyway
                .configure()
                .configuration(flyway.configuration)
                .dataSource(url, null, null)
                .baselineOnMigrate(false)
                .cleanDisabled(true)
                .validateOnMigrate(true)
                .load()
                .migrate()
            SchemaMappingValidator(connect(copy)).validate(BusinessTables.all)
        } catch (_: FlywayException) {
            throw BackupFailure(BackupFailure.UNSUPPORTED_SCHEMA)
        } catch (_: RuntimeException) {
            throw BackupFailure(BackupFailure.UNSUPPORTED_SCHEMA)
        }
    }

    /**
     * The analysis of [copy] against a fresh snapshot of the live database: the works of the result
     * (the backup's with the server library, else the live ones), its download records (the backup's
     * with the download records, else the live ones), row counts per group, pending configuration,
     * the account of [restorerId] against the file and the live library.
     */
    fun analyse(
        copy: Path,
        sources: List<BackupSourceReference>,
        secrets: List<BackupSecret>,
        groups: Set<BackupGroup>,
        restorerId: String?,
    ): RestorePreparation =
        withLiveCopy(copy.resolveSibling("live-analysis.sqlite")) { current ->
            SqliteBackupDatabase.open(copy).use { connection ->
                val library = if (BackupGroup.SERVER_LIBRARY in groups) connection else current
                val records = if (BackupGroup.DOWNLOAD_RECORDS in groups) connection else current
                val counts = SqliteBackupDatabase.rowCounts(connection)
                val perGroup =
                    BackupGroup.entries.associate { group ->
                        group.id to
                            BackupTablePlan.tablesOf(group).sumOf { counts[it] ?: 0 }
                    }
                val labels = secrets.mapTo(mutableSetOf()) { it.label }
                val liveWorks =
                    SqliteBackupDatabase
                        .rows(current, "server_library_entries", listOf("library_id", "source_id", "manga_id"))
                        .map { RestoreLiveWork(it[0]!!, it[1], it[2]) }
                RestorePreparation(
                    sources,
                    works(library),
                    jobs(records),
                    perGroup,
                    pending(connection, labels),
                    account(connection, current, groups, restorerId),
                    liveWorks,
                )
            }
        }

    private fun works(connection: Connection): List<RestoreWork> {
        val chapters =
            SqliteBackupDatabase
                .rows(
                    connection,
                    "server_library_chapters",
                    listOf("library_id", "chapter_id", "chapter_json", "number_canonical", "chapter_key"),
                ).groupBy({ it[0]!! }) { row ->
                    val name = runCatching { CatalogJson.chapter(row[2]!!).name }.getOrDefault(row[1]!!)
                    RestoreChapterRef(row[1]!!, name, row[3], row[4])
                }
        return SqliteBackupDatabase
            .rows(
                connection,
                "server_library_entries",
                listOf("library_id", "source_id", "manga_id", "snapshot_json", "title", "kept_title"),
            ).map { row ->
                val title = row[4]?.takeIf(String::isNotEmpty) ?: row[0]!!
                // The outputs of a work name it as the library shows it.
                val manga = runCatching { CatalogJson.details(row[3]!!).manga.copy(title = title) }.getOrNull()
                RestoreWork(
                    row[0]!!,
                    title,
                    row[1],
                    row[2],
                    chapters[row[0]].orEmpty(),
                    mangaSnapshot = manga,
                    titleChosen = row[5] != null,
                )
            }
    }

    /**
     * The download records of [connection]: its downloaded chapters and the candidates its migration
     * left (the completed jobs of a backup from before downloaded chapters existed).
     */
    private fun jobs(connection: Connection): List<RestoreJobRecord> =
        listOf("downloaded_chapters", "download_candidates").flatMap { table ->
            SqliteBackupDatabase
                .rows(connection, table, listOf("download_id", "library_id", "source_id", "manga_id", "chapter_id"))
                .map { RestoreJobRecord(it[0]!!, it[1], it[2]!!, it[3]!!, it[4]!!) }
        }

    /** The account of [restorerId] against the backup's accounts, when the file has them. */
    private fun account(
        backup: Connection,
        current: Connection,
        groups: Set<BackupGroup>,
        restorerId: String?,
    ): RestoreAccount? {
        if (restorerId == null || BackupGroup.USERS !in groups) return null
        val accounts = SqliteBackupDatabase.rows(backup, "users", listOf("public_id", "username"))
        val inFile = accounts.any { it[0] == restorerId }
        val username =
            SqliteBackupDatabase.rows(current, "users", listOf("public_id", "username")).firstOrNull { it[0] == restorerId }?.get(1)
        val conflict = !inFile && username != null && accounts.any { it[1].equals(username, ignoreCase = true) }
        return RestoreAccount(restorerId, inFile, conflict)
    }

    /**
     * Simulates replacing [groups] of a fresh copy of the live database with [copy] and returns the
     * rows removed outside them and the sessions that end, and whether an enabled administrator is left.
     */
    fun impact(
        copy: Path,
        groups: Set<BackupGroup>,
        account: SqliteGroupMerge.Account?,
    ): Pair<RestoreImpact, Boolean> =
        withLiveCopy(copy.resolveSibling("live-impact.sqlite")) { connection ->
            attach(connection, copy)
            val before = SqliteBackupDatabase.rowCounts(connection)
            val changed = changedAccounts(connection, groups)
            val defaults = SqliteDefaultCategoryRemap.before(connection, groups)
            SqliteGroupMerge(connection).merge(groups, account)
            val discarded = defaults.apply()
            endSessions(connection, changed)
            val after = SqliteBackupDatabase.rowCounts(connection)
            RestoreImpact(
                removed(before, after, groups),
                sessionsEnded(before, after),
                serverDefaultsDiscarded = discarded.server,
                personalDefaultsDiscarded = discarded.personal,
            ) to administrators(connection)
        }

    /** Runs [block] on a consistent copy of the live database at [path], deleted afterwards. */
    private fun <T> withLiveCopy(
        path: Path,
        block: (Connection) -> T,
    ): T {
        Files.deleteIfExists(path)
        try {
            live.connection.use { SqliteBackupDatabase.vacuumInto(it, path) }
            return SqliteBackupDatabase.open(path).use(block)
        } finally {
            Files.deleteIfExists(path)
        }
    }

    private fun attach(
        connection: Connection,
        copy: Path,
    ) = SqliteBackupDatabase.attach(connection, copy, "backup")

    /** The ids of the accounts the file changes in a way that ends their sessions (another password, disabled). */
    private fun changedAccounts(
        connection: Connection,
        groups: Set<BackupGroup>,
    ): List<Int> {
        if (BackupGroup.USERS !in groups) return emptyList()
        return connection.createStatement().use { statement ->
            statement
                .executeQuery(
                    "SELECT m.id FROM main.users m JOIN backup.users b ON b.public_id = m.public_id " +
                        "WHERE b.password_hash <> m.password_hash OR b.disabled = 1",
                ).use { buildList { while (it.next()) add(it.getInt(1)) } }
        }
    }

    private fun endSessions(
        connection: Connection,
        accounts: List<Int>,
    ) {
        accounts.forEach { id ->
            connection.prepareStatement("DELETE FROM main.user_sessions WHERE user_id = ?").use {
                it.setInt(1, id)
                it.executeUpdate()
            }
        }
    }

    private fun administrators(connection: Connection): Boolean =
        connection.createStatement().use { statement ->
            statement.executeQuery("SELECT count(*) FROM main.users WHERE role = 'admin' AND disabled = 0").use {
                it.next()
                it.getLong(1) > 0
            }
        }

    private fun removed(
        before: Map<String, Long>,
        after: Map<String, Long>,
        groups: Set<BackupGroup>,
    ): Map<String, Long> =
        before
            .mapNotNull { (table, count) ->
                val group = BackupTablePlan.groupOf(table)?.takeIf { it !in groups } ?: return@mapNotNull null
                val gone = count - (after[table] ?: 0)
                if (gone > 0) group.id to gone else null
            }.groupBy({ it.first }) { it.second }
            .mapValues { (_, values) -> values.sum() }

    private fun sessionsEnded(
        before: Map<String, Long>,
        after: Map<String, Long>,
    ): Long = ((before["user_sessions"] ?: 0) - (after["user_sessions"] ?: 0)).coerceAtLeast(0)

    /** The configuration a restore leaves pending because the backup holds no secret for it. */
    private fun pending(
        connection: Connection,
        labels: Set<String>,
    ): List<String> {
        val pending = mutableListOf<String>()

        fun missing(column: BackupSecretColumn): Boolean =
            SqliteBackupDatabase.rows(connection, column.table, column.keys).any { keys -> column.label(keys) !in labels }
        val columns = BackupSecretColumns.all.associateBy { "${it.table}.${it.column}" }
        if (missing(columns.getValue("tracker_connections.access_token")) || missing(columns.getValue("tracker_clients.client_id"))) {
            pending += "trackers"
        }
        if (missing(columns.getValue("repository_headers.headers"))) pending += "repositories"
        if (missing(columns.getValue("webhook_headers.value_secret"))) pending += "webhooks"
        val backup = SqliteBackupDatabase.rows(connection, "backup_settings", listOf("use_password")).firstOrNull()
        if (backup != null && backup[0] == "1" && "backup:password" !in labels) pending += "backup-password"
        // An active second factor whose secret the file lacks is turned off unless the current one is kept.
        SqliteBackupDatabase
            .rows(connection, "users", listOf("username", "public_id", "second_factor_confirmed_at"))
            .filter { it[2] != null && "user:${it[1]}:second-factor" !in labels }
            .forEach { pending += "second-factor:${it[0]}" }
        return pending
    }

    /** The covers the rows of the prepared [copy] describe. */
    fun covers(copy: Path): List<BackupCover> = SqliteBackupDatabase.open(copy).use(SqliteBackupDatabase::covers)

    /** Writes a consistent copy of the live database to [target], replacing an older one; its secrets stay under the local key. */
    fun safetyCopy(target: Path) {
        val partial = target.resolveSibling("${target.fileName}.partial")
        Files.deleteIfExists(partial)
        live.connection.use { SqliteBackupDatabase.vacuumInto(it, partial) }
        // Undoing the restore finds the chapters it moved meanwhile.
        SqliteBackupDatabase.open(partial).use(::waitForFolders)
        Files.move(partial, target, java.nio.file.StandardCopyOption.REPLACE_EXISTING, java.nio.file.StandardCopyOption.ATOMIC_MOVE)
    }

    /** Every downloaded chapter waits for one look at its folder at the next start. */
    private fun waitForFolders(connection: Connection) {
        connection.createStatement().use {
            it.executeUpdate(
                "INSERT OR IGNORE INTO work_folder_moves (download_id) SELECT download_id FROM downloaded_chapters ORDER BY id",
            )
        }
    }

    /** What finalising a prepared copy writes, decided by the restore session. */
    class Finalisation(
        val groups: Set<BackupGroup>,
        val account: SqliteGroupMerge.Account?,
        val removedWorks: Collection<String>,
        val replacements: Map<String, app.mangahappiness.domain.models.catalog.MangaDetails>,
        /** True when the downloads were reviewed; otherwise every output stays as it is. */
        val downloads: Boolean,
        /** The outputs that may stay: linked, recognized by their manifest or assigned by hand. */
        val kept: List<KeptOutput>,
        val secrets: List<BackupSecret>,
        val keepSecrets: Boolean,
        /** The sources to keep installed when the others are uninstalled; null keeps every installation. */
        val listedSources: Collection<String>?,
    )

    /** What finalising did besides the reading progress left without a chapter. */
    class Finalised(
        val unmatched: List<String>,
        val impact: RestoreImpact,
        val uninstalled: List<String>,
        /** Kept outputs that lost to another output of the same chapter; their files are deleted. */
        val superseded: List<String>,
    )

    /**
     * An output that may stay as a downloaded chapter: its id, the work and chapter it belongs to,
     * where it is (relative to the download folder) and what its manifest says, used when no download
     * record names it. [modifiedAt] orders outputs without a record.
     */
    class KeptOutput(
        val downloadId: String,
        val libraryId: String,
        val sourceId: String,
        val mangaId: String,
        val chapterId: String,
        val relativePath: String,
        val format: OutputFormat,
        val fileCount: Int,
        val bytes: Long,
        val chapterNumber: String?,
        val mangaTitle: String,
        val chapterName: String,
        val modifiedAt: Long,
    )

    /**
     * Builds the restored database in [copy], a copy of the live database (the safety copy): the
     * groups of [backup] replace their tables by identity, the confirmed decisions are applied
     * (uninstalled sources, works left out or moved, downloads, secrets under the local key) and the
     * sessions of removed or changed accounts end. With every group in the file, the execution state
     * of the live server goes too, as on a new installation. A result without an enabled
     * administrator is `RESTORE_NO_ADMIN`.
     */
    fun finalise(
        copy: Path,
        backup: Path,
        plan: Finalisation,
    ): Finalised {
        val unmatched = mutableListOf<String>()
        val restored = restoredLabels(backup, plan.groups)
        val impact: RestoreImpact
        val uninstalled: List<String>
        val superseded: List<String>
        val discarded: SqliteDefaultCategoryRemap.Discarded
        SqliteBackupDatabase.open(copy).use { connection ->
            val before = SqliteBackupDatabase.rowCounts(connection)
            val liveSecrets = liveSecrets(connection)
            val proxyRestore = SqliteProxyRestore(connection, cipher, plan.groups)
            attach(connection, backup)
            // A backup from before downloaded chapters keeps its download records as candidates.
            val candidates = records(connection, if (BackupGroup.DOWNLOAD_RECORDS in plan.groups) "backup" else "main")
            connection.autoCommit = false
            val changed = changedAccounts(connection, plan.groups)
            val defaults = SqliteDefaultCategoryRemap.before(connection, plan.groups)
            SqliteGroupMerge(connection).merge(plan.groups, plan.account)
            discarded = defaults.apply()
            if (BackupGroup.SOURCES in plan.groups) relinkInstallations(connection)
            endSessions(connection, changed)
            if (plan.groups.containsAll(BackupGroup.COMPLETE)) clearExecutionState(connection)
            connection.commit()
            connection.autoCommit = true
            connection.createStatement().use { it.execute("DETACH DATABASE backup") }
            connection.autoCommit = false
            uninstalled = uninstall(connection, plan.listedSources)
            plan.removedWorks.forEach { removeWork(connection, it) }
            plan.replacements.forEach { (libraryId, details) -> unmatched += replace(connection, libraryId, details) }
            superseded = if (plan.downloads) downloads(connection, plan, candidates) else emptyList()
            secrets(connection, plan.secrets, liveSecrets, plan.keepSecrets, restored)
            proxyRestore.reconcile()
            if (!administrators(connection)) throw BackupFailure(BackupFailure.RESTORE_NO_ADMIN)
            waitForFolders(connection)
            val after = SqliteBackupDatabase.rowCounts(connection)
            impact =
                RestoreImpact(
                    removed(before, after, plan.groups),
                    sessionsEnded(before, after),
                    serverDefaultsDiscarded = discarded.server,
                    personalDefaultsDiscarded = discarded.personal,
                )
            connection.commit()
        }
        SqliteBackupDatabase.open(copy).use { it.createStatement().use { s -> s.execute("PRAGMA journal_mode = DELETE") } }
        return Finalised(unmatched, impact, uninstalled, superseded)
    }

    /**
     * The execution state and history of the live server, cleared when the file replaces every group;
     * sessions, the key check and installations stay.
     */
    private fun clearExecutionState(connection: Connection) {
        // Pending output removals stay, so outputs a restore does not bring back are still deleted.
        val kept =
            setOf(
                "user_sessions",
                "secret_key_check",
                "source_installations",
                "server_library_chapter_thumbnails",
                "output_removals",
                "work_folders",
            )
        SqliteBackupDatabase.clear(
            connection,
            BackupTablePlan.tables
                .filterValues { it == BackupTableTreatment.Excluded }
                .keys
                .filter { it !in kept },
        )
    }

    /**
     * Links each repository installation without a registered origin to the restored repository whose
     * address (current or previous) is its origin URL, as a successful refresh of that repository
     * would. An installation already linked keeps its repository.
     */
    private fun relinkInstallations(connection: Connection) {
        connection.createStatement().use {
            it.executeUpdate(
                """
                UPDATE source_installations AS i SET repository_id = (
                    SELECT r.external_id FROM source_repositories r
                    WHERE r.url = i.origin_url
                        OR EXISTS (SELECT 1 FROM json_each(r.previous_urls_json) p WHERE p.value = i.origin_url)
                    ORDER BY r.url = i.origin_url DESC, r.id
                    LIMIT 1
                )
                WHERE i.repository_id IS NULL AND i.origin_kind = 'REPOSITORY' AND i.origin_url IS NOT NULL
                """.trimIndent(),
            )
        }
    }

    /** Removes the installations of the sources outside [listed]; null keeps every one. Returns the sources removed. */
    private fun uninstall(
        connection: Connection,
        listed: Collection<String>?,
    ): List<String> {
        if (listed == null) return emptyList()
        val removed =
            SqliteBackupDatabase.rows(connection, "source_installations", listOf("source_id")).mapNotNull { it[0] }.filter { it !in listed }
        removed.forEach { sourceId ->
            connection.prepareStatement("DELETE FROM source_proxy_modes WHERE source_id = ?").use {
                it.setString(1, sourceId)
                it.executeUpdate()
            }
            connection.prepareStatement("DELETE FROM source_installations WHERE source_id = ?").use {
                it.setString(1, sourceId)
                it.executeUpdate()
            }
        }
        return removed
    }

    /** The secret labels of the rows [backup] restores (its rows of the replaced groups). */
    private fun restoredLabels(
        backup: Path,
        groups: Set<BackupGroup>,
    ): Set<String> =
        SqliteBackupDatabase.open(backup).use { connection ->
            BackupSecretColumns.all
                .filter { BackupTablePlan.groupOf(it.table) in groups }
                .flatMapTo(mutableSetOf()) { column ->
                    if (column.table == "source_proxy_modes") {
                        SqliteBackupDatabase
                            .rows(connection, column.table, column.keys + "mode")
                            .filter { it.last() == "OVERRIDE" }
                            .map { column.label(it.dropLast(1)) }
                    } else {
                        SqliteBackupDatabase.rows(connection, column.table, column.keys).map(column.label)
                    }
                }
        }

    /** The stored (encrypted) secrets of the live copy, by label. */
    private fun liveSecrets(connection: Connection): Map<String, String> =
        BackupSecretColumns.all
            .flatMap { column ->
                SqliteBackupDatabase.rows(connection, column.table, column.keys + column.column).mapNotNull { row ->
                    val value = row.last()?.takeIf { it != BackupSecretColumns.BLANK } ?: return@mapNotNull null
                    column.label(row.dropLast(1)) to value
                }
            }.toMap()

    /** Leaves a work out: its entry (and with it every personal link, category and tracker link) and its progress. */
    private fun removeWork(
        connection: Connection,
        libraryId: String,
    ) {
        val binding =
            SqliteBackupDatabase.rows(connection, "server_library_entries", listOf("library_id", "source_id", "manga_id")).firstOrNull {
                it[0] ==
                    libraryId
            }
        // Its downloaded chapters keep the entry from going; their outputs are among the deletions.
        connection.prepareStatement("DELETE FROM downloaded_chapters WHERE library_id = ?").use {
            it.setString(1, libraryId)
            it.executeUpdate()
        }
        connection.prepareStatement("DELETE FROM server_library_entries WHERE library_id = ?").use {
            it.setString(1, libraryId)
            it.executeUpdate()
        }
        if (binding?.get(1) != null) {
            connection.prepareStatement("DELETE FROM chapter_progress WHERE source_id = ? AND manga_id = ?").use {
                it.setString(1, binding[1])
                it.setString(2, binding[2])
                it.executeUpdate()
            }
        }
    }

    /**
     * Moves a work to another source, keeping its library id: the new chapter list replaces the old
     * one (a chapter keeps the key of the old chapter with its canonical number) and reading progress
     * follows the canonical numbers. A local chapter whose number the new list does not have is kept,
     * naming the new source work, so its imported download stays with the work. Returns the chapters
     * whose progress found no match.
     */
    private fun replace(
        connection: Connection,
        libraryId: String,
        details: app.mangahappiness.domain.models.catalog.MangaDetails,
    ): List<String> {
        val entry =
            SqliteBackupDatabase
                .rows(
                    connection,
                    "server_library_entries",
                    listOf("library_id", "source_id", "manga_id", "title", "kept_title"),
                ).first {
                    it[0] ==
                        libraryId
                }
        val title = entry[3]?.takeIf(String::isNotEmpty) ?: libraryId
        val old =
            SqliteBackupDatabase
                .rows(
                    connection,
                    "server_library_chapters",
                    listOf(
                        "library_id",
                        "chapter_id",
                        "chapter_json",
                        "number_canonical",
                        "chapter_key",
                        "local_chapter",
                        "first_seen_at",
                        "release_date",
                        "superseded_by",
                    ),
                ).filter { it[0] == libraryId }
        val keyByNumber = old.filter { it[3] != null && it[4] != null }.associate { it[3] to it[4] }
        val numberById = old.associate { it[1] to it[3] }
        val nameById = old.associate { it[1] to runCatching { CatalogJson.chapter(it[2]!!).name }.getOrDefault(it[1]!!) }
        val sourceId = details.manga.reference.sourceId
        val mangaId = details.manga.reference.id
        connection
            .prepareStatement(
                // What a person chose stays with the new source: the snapshot holds only the source's
                // values. The title and cover columns searches read follow both.
                "UPDATE server_library_entries SET source_id = ?, manga_id = ?, snapshot_json = ?, " +
                    "title = COALESCE(kept_title, ?), source_cover = ?, " +
                    "metadata_revision = metadata_revision + 1, " +
                    "binding_revision = binding_revision + 1, " +
                    "source_revision = NULL, chapters_obtained_at = ? WHERE library_id = ?",
            ).use {
                it.setString(1, sourceId)
                it.setString(2, mangaId)
                it.setString(3, CatalogJson.encodeDetails(details))
                it.setString(4, details.manga.title)
                it.setInt(5, if (hasSourceCover(details.manga.coverUrl)) 1 else 0)
                it.setLong(6, now())
                it.setString(7, libraryId)
                it.executeUpdate()
            }
        replaceTitles(connection, libraryId, details.manga, title, entry[4] ?: details.manga.title)
        connection.prepareStatement("DELETE FROM server_library_chapters WHERE library_id = ?").use {
            it.setString(1, libraryId)
            it.executeUpdate()
        }
        val newByNumber = mutableMapOf<String, Pair<String, String>>()
        val used = mutableSetOf<String>()
        details.chapters.forEachIndexed { position, chapter ->
            val number = ChapterNumber.of(chapter)?.text
            val key =
                number?.let(keyByNumber::get)?.takeIf { used -> newByNumber.values.none { it.second == used } }
                    ?: UUID.randomUUID().toString()
            if (number != null && number !in newByNumber) newByNumber[number] = chapter.reference.id to key
            connection
                .prepareStatement(
                    "INSERT INTO server_library_chapters (library_id, chapter_id, chapter_json, number_canonical, position, " +
                        "first_seen_at, " +
                        "last_seen_at, available_at_source, chapter_key) VALUES (?, ?, ?, ?, ?, ?, ?, 1, ?)",
                ).use {
                    it.setString(1, libraryId)
                    it.setString(2, chapter.reference.id)
                    it.setString(3, CatalogJson.encodeChapter(chapter))
                    it.setString(4, number)
                    it.setInt(5, position)
                    it.setLong(6, now())
                    it.setLong(7, now())
                    it.setString(8, key)
                    it.executeUpdate()
                }
            used += key
        }
        // A local chapter the old source had merged comes back too when the new source lacks its number.
        val locals = old.filter { it[5] == "1" && it[4] != null && it[4] !in used }.distinctBy { it[4] }
        locals.forEachIndexed { index, row ->
            val stored = CatalogJson.chapter(checkNotNull(row[2]))
            val local = stored.copy(reference = stored.reference.copy(sourceId = sourceId), mangaId = mangaId)
            connection
                .prepareStatement(
                    "INSERT INTO server_library_chapters (library_id, chapter_id, chapter_json, number_canonical, position, " +
                        "first_seen_at, last_seen_at, available_at_source, chapter_key, release_date, local_chapter) " +
                        "VALUES (?, ?, ?, ?, ?, ?, ?, 0, ?, ?, 1)",
                ).use {
                    it.setString(1, libraryId)
                    it.setString(2, row[1])
                    it.setString(3, CatalogJson.encodeChapter(local))
                    it.setString(4, row[3])
                    it.setInt(5, details.chapters.size + index)
                    it.setLong(6, row[6]?.toLongOrNull() ?: now())
                    it.setLong(7, now())
                    it.setString(8, row[4])
                    it.setString(9, row[7])
                    it.executeUpdate()
                }
        }
        val unmatched = mutableListOf<String>()
        val progress =
            SqliteBackupDatabase
                .rows(connection, "chapter_progress", listOf("id", "source_id", "manga_id", "chapter_id"))
                .filter { it[1] == entry[1] && it[2] == entry[2] }
        for (row in progress) {
            val target = numberById[row[3]]?.let(newByNumber::get)
            val moved =
                target != null &&
                    try {
                        connection
                            .prepareStatement(
                                "UPDATE chapter_progress SET source_id = ?, manga_id = ?, chapter_id = ?, chapter_key = ? WHERE id = ?",
                            ).use {
                                it.setString(1, sourceId)
                                it.setString(2, mangaId)
                                it.setString(3, target.first)
                                it.setString(4, target.second)
                                it.setInt(5, row[0]!!.toInt())
                                it.executeUpdate() == 1
                            }
                    } catch (_: SQLException) {
                        false
                    }
            if (!moved) {
                connection.prepareStatement("DELETE FROM chapter_progress WHERE id = ?").use {
                    it.setInt(1, row[0]!!.toInt())
                    it.executeUpdate()
                }
                unmatched += "$title: ${nameById[row[3]] ?: row[3]}"
            }
        }
        val history =
            SqliteBackupDatabase
                .rows(connection, "reading_history", listOf("id", "library_id", "source_id", "manga_id", "chapter_id"))
                .filter { it[1] == libraryId && it[2] == entry[1] && it[3] == entry[2] }
        connection
            .prepareStatement(
                "UPDATE reading_history SET source_id = ?, manga_id = ?, chapter_id = ? WHERE id = ?",
            ).use { statement ->
                for (row in history) {
                    val next = numberById[row[4]]?.let(newByNumber::get) ?: continue
                    statement.setString(1, sourceId)
                    statement.setString(2, mangaId)
                    statement.setString(3, next.first)
                    statement.setInt(4, row[0]!!.toInt())
                    statement.addBatch()
                }
                statement.executeBatch()
            }
        return unmatched.distinct()
    }

    /** The alternative names of [libraryId] once it follows [source]: the new source's, with the ones people added or removed. */
    private fun replaceTitles(
        connection: Connection,
        libraryId: String,
        source: Manga,
        before: String,
        after: String,
    ) {
        val current =
            SqliteBackupDatabase
                .rows(connection, "server_library_titles", listOf("library_id", "title", "origin", "removed", "position"))
                .filter { it[0] == libraryId }
                .sortedBy { it[4]!!.toInt() }
                .map { WorkTitle(it[1]!!, WorkTitleOrigin.valueOf(it[2]!!), it[3] == "1") }
        val next = WorkTitleBusinessService.renamed(WorkTitleBusinessService.fromSource(current, source), before, after)
        connection.prepareStatement("DELETE FROM server_library_titles WHERE library_id = ?").use {
            it.setString(1, libraryId)
            it.executeUpdate()
        }
        connection
            .prepareStatement(
                "INSERT INTO server_library_titles (library_id, title, folded, origin, removed, position) VALUES (?, ?, ?, ?, ?, ?)",
            ).use { statement ->
                next.forEachIndexed { position, name ->
                    statement.setString(1, libraryId)
                    statement.setString(2, name.title)
                    statement.setString(3, WorkTitleBusinessService.folded(name.title))
                    statement.setString(4, name.origin.name)
                    statement.setInt(5, if (name.removed) 1 else 0)
                    statement.setInt(6, position)
                    statement.addBatch()
                }
                statement.executeBatch()
            }
    }

    /** A download record of the result: a downloaded chapter or a candidate, by download id. */
    private class Record(
        val createdAt: Long,
        val origin: String,
        val chapterNumber: String?,
        val mangaTitle: String,
        val chapterName: String,
        val bytes: Long,
    )

    /** The candidates of [schema] (`main` or `backup`), which count as download records, by download id. */
    private fun records(
        connection: Connection,
        schema: String,
    ): Map<String, Record> =
        connection
            .prepareStatement(
                "SELECT download_id, created_at, origin, chapter_number, manga_title, chapter_name, bytes FROM $schema.download_candidates",
            ).use { statement ->
                statement.executeQuery().use { result ->
                    buildMap {
                        while (result.next()) {
                            put(
                                result.getString(1),
                                Record(
                                    result.getLong(2),
                                    result.getString(3),
                                    result.getString(4),
                                    result.getString(5),
                                    result.getString(6),
                                    result.getLong(7),
                                ),
                            )
                        }
                    }
                }
            }

    /**
     * Makes the kept outputs the downloaded chapters of the result, at most one per chapter (its key in
     * the restored list of its work, or its identity without a key): the one with a download record
     * (the newest record when there are several), else the most recently written one. A recorded
     * output keeps its record's data and origin; one without a record becomes `RESTORED`. Every other
     * downloaded chapter is deleted, the candidates are emptied and the pending removals of the ids
     * that stay are dropped; no download job is created or changed. Returns the outputs that lost to
     * another output of their chapter, to delete.
     */
    private fun downloads(
        connection: Connection,
        plan: Finalisation,
        candidates: Map<String, Record>,
    ): List<String> {
        val listed =
            SqliteBackupDatabase.rows(
                connection,
                "server_library_chapters",
                listOf("library_id", "chapter_id", "chapter_key", "number_canonical"),
            )
        val keys = listed.associate { (it[0] to it[1]) to it[2] }
        val numbers = listed.associate { (it[0] to it[1]) to it[3] }
        val records =
            SqliteBackupDatabase
                .rows(
                    connection,
                    "downloaded_chapters",
                    listOf("download_id", "created_at", "origin", "chapter_number", "manga_title", "chapter_name", "bytes"),
                ).associate { it[0]!! to Record(it[1]!!.toLong(), it[2]!!, it[3], it[4]!!, it[5]!!, it[6]!!.toLong()) } + candidates
        val keyOf = { output: KeptOutput -> keys[output.libraryId to output.chapterId] }
        val numberOf = { output: KeptOutput ->
            numbers[output.libraryId to output.chapterId] ?: records[output.downloadId]?.chapterNumber ?: output.chapterNumber
        }
        // A work keeps one download per number, whichever version or source each is of.
        val winners =
            plan.kept
                .groupBy { output ->
                    numberOf(output)?.let { listOf("number", output.libraryId, it) }
                        ?: keyOf(output)?.let { listOf("key", output.libraryId, it) }
                        ?: listOf("identity", output.sourceId, output.mangaId, output.chapterId)
                }.values
                .map { outputs ->
                    outputs
                        .sortedWith(
                            compareByDescending<KeptOutput> { it.downloadId in records }
                                .thenByDescending { records[it.downloadId]?.createdAt ?: it.modifiedAt }
                                .thenByDescending { it.downloadId },
                        ).first()
                }
        val chosen = winners.mapTo(mutableSetOf()) { it.downloadId }
        connection.createStatement().use {
            it.executeUpdate("DELETE FROM download_candidates")
            it.executeUpdate("DELETE FROM downloaded_chapters")
        }
        val time = now()
        connection
            .prepareStatement(
                "INSERT INTO downloaded_chapters (download_id, library_id, chapter_key, source_id, manga_id, chapter_id, chapter_number, " +
                    "manga_title, chapter_name, relative_path, format, file_count, bytes, origin, created_at) " +
                    "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
            ).use { insert ->
                for (output in winners) {
                    val record = records[output.downloadId]
                    insert.setString(1, output.downloadId)
                    insert.setString(2, output.libraryId)
                    insert.setString(3, keyOf(output))
                    insert.setString(4, output.sourceId)
                    insert.setString(5, output.mangaId)
                    insert.setString(6, output.chapterId)
                    insert.setString(7, numberOf(output))
                    insert.setString(8, record?.mangaTitle ?: output.mangaTitle)
                    insert.setString(9, record?.chapterName ?: output.chapterName)
                    insert.setString(10, output.relativePath)
                    insert.setString(11, output.format.name)
                    insert.setInt(12, output.fileCount)
                    insert.setLong(13, record?.bytes?.takeIf { it > 0 } ?: output.bytes)
                    insert.setString(14, record?.origin ?: DownloadOrigin.RESTORED.name)
                    insert.setLong(15, record?.createdAt ?: time)
                    insert.executeUpdate()
                }
            }
        connection.prepareStatement("DELETE FROM output_removals WHERE download_id = ?").use { delete ->
            for (id in chosen) {
                delete.setString(1, id)
                delete.executeUpdate()
            }
        }
        return plan.kept.map { it.downloadId }.filter { it !in chosen }
    }

    /**
     * Sets the secrets of the rows the backup restored ([restored] labels): the backup's value
     * encrypted with the local key, bound to its row, else the current one when [keepCurrent] and the
     * live server had it; a row whose secret is missing loses what depends on it (deleted), and a
     * schedule that needs a password it does not have is turned off. Rows the backup did not restore
     * keep their secrets as they are.
     */
    private fun secrets(
        connection: Connection,
        secrets: List<BackupSecret>,
        current: Map<String, String>,
        keepCurrent: Boolean,
        restored: Set<String>,
    ) {
        val values = secrets.associate { it.label to it.value }
        BackupSecretColumns.all.forEach { column ->
            SqliteBackupDatabase.rows(connection, column.table, column.keys).forEach { keys ->
                val label = column.label(keys)
                if (label !in restored) return@forEach
                val where = column.keys.joinToString(" AND ") { "${SqliteBackupDatabase.quote(it)} = ?" }
                val value = values[label]
                val stored = if (keepCurrent) current[label] else null
                when {
                    value == null && stored != null -> {
                        connection
                            .prepareStatement(
                                "UPDATE ${SqliteBackupDatabase.quote(
                                    column.table,
                                )} SET ${SqliteBackupDatabase.quote(column.column)} = ? WHERE $where",
                            ).use { statement ->
                                statement.setString(1, stored)
                                keys.forEachIndexed { index, key -> statement.setString(index + 2, key) }
                                statement.executeUpdate()
                            }
                    }

                    value != null -> {
                        connection
                            .prepareStatement(
                                "UPDATE ${SqliteBackupDatabase.quote(
                                    column.table,
                                )} SET ${SqliteBackupDatabase.quote(column.column)} = ? WHERE $where",
                            ).use { statement ->
                                statement.setString(1, cipher.encrypt(value, label))
                                keys.forEachIndexed { index, key -> statement.setString(index + 2, key) }
                                statement.executeUpdate()
                            }
                    }

                    column.deleteWhenMissing -> {
                        val delete = "DELETE FROM ${SqliteBackupDatabase.quote(column.table)} WHERE $where"
                        connection.prepareStatement(delete).use { statement ->
                            keys.forEachIndexed { index, key -> statement.setString(index + 1, key) }
                            statement.executeUpdate()
                        }
                    }

                    column.notNull -> {
                        // A NOT NULL secret without a value keeps its placeholder; its row stays unusable until reconfigured.
                    }

                    else -> {
                        connection
                            .prepareStatement(
                                "UPDATE ${SqliteBackupDatabase.quote(
                                    column.table,
                                )} SET ${SqliteBackupDatabase.quote(column.column)} = NULL WHERE $where",
                            ).use { statement ->
                                keys.forEachIndexed { index, key -> statement.setString(index + 1, key) }
                                statement.executeUpdate()
                            }
                    }
                }
            }
        }
        connection.createStatement().use {
            it.executeUpdate(
                "UPDATE backup_settings SET enabled = 0, disabled_reason = 'PASSWORD_MISSING' WHERE use_password = 1 AND password_secret IS NULL AND enabled = 1",
            )
            // A second factor without its secret is off, with its recovery codes; a setup never confirmed is dropped.
            it.executeUpdate(
                "UPDATE users SET second_factor_secret = NULL, second_factor_started_at = NULL, second_factor_confirmed_at = NULL, " +
                    "second_factor_last_step = NULL WHERE second_factor_secret IS NULL OR second_factor_confirmed_at IS NULL",
            )
            it.executeUpdate(
                "DELETE FROM user_recovery_codes WHERE user_id IN (SELECT id FROM users WHERE second_factor_confirmed_at IS NULL)",
            )
        }
    }

    private fun connect(copy: Path): Database =
        Database.connect("jdbc:sqlite:${copy.toAbsolutePath()}?foreign_keys=on", databaseConfig = DatabaseConfig { defaultMaxAttempts = 1 })
}
