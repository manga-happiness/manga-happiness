package app.mangahappiness.infrastructure.storage.exposed.adapters

import app.mangahappiness.application.AccountFailure
import app.mangahappiness.application.stores.LibraryAutomationStore
import app.mangahappiness.domain.models.catalog.ChapterNumber
import app.mangahappiness.domain.models.library.AutomaticDownloadSettings
import app.mangahappiness.domain.models.library.AutomaticRemovalSettings
import app.mangahappiness.domain.models.library.ChapterDiscovery
import app.mangahappiness.domain.models.library.DiscoveryOrigin
import app.mangahappiness.domain.models.library.DiscoveryOutcome
import app.mangahappiness.domain.models.library.ReadaheadSettings
import app.mangahappiness.domain.models.library.RemovalMode
import app.mangahappiness.domain.models.progress.ChapterIdentity
import app.mangahappiness.infrastructure.storage.CatalogJson
import app.mangahappiness.infrastructure.storage.exposed.BusinessDatabase
import app.mangahappiness.infrastructure.storage.exposed.tables.ChapterDiscoveriesTable
import app.mangahappiness.infrastructure.storage.exposed.tables.ChapterDiscoveryItemsTable
import app.mangahappiness.infrastructure.storage.exposed.tables.LibraryAutomationSettingsTable
import app.mangahappiness.infrastructure.storage.exposed.tables.PendingRemovalsTable
import app.mangahappiness.infrastructure.storage.exposed.tables.RemovalRuleUsersTable
import app.mangahappiness.infrastructure.storage.exposed.tables.ServerLibraryChaptersTable
import app.mangahappiness.infrastructure.storage.exposed.tables.UsersTable
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.SortOrder
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.inList
import org.jetbrains.exposed.v1.core.less
import org.jetbrains.exposed.v1.jdbc.batchInsert
import org.jetbrains.exposed.v1.jdbc.deleteAll
import org.jetbrains.exposed.v1.jdbc.deleteWhere
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.update

internal class LibraryAutomationPersistenceAdapter(
    private val db: BusinessDatabase,
) : LibraryAutomationStore {
    override fun addPendingRemoval(
        userId: String,
        chapter: ChapterIdentity,
        at: Long,
    ) = db.write {
        val row = pendingRow(userId, chapter)
        if (row == null) {
            val key = ChapterKeyLookup.key(chapter)
            PendingRemovalsTable.insert {
                it[PendingRemovalsTable.userId] = userId
                it[sourceId] = chapter.sourceId
                it[mangaId] = chapter.mangaId
                it[chapterId] = chapter.chapterId
                it[createdAt] = at
                it[touchedAt] = at
                it[chapterKey] = key
            }
        } else {
            val key = row[PendingRemovalsTable.chapterKey] ?: ChapterKeyLookup.key(chapter)
            PendingRemovalsTable.update({ PendingRemovalsTable.id eq row[PendingRemovalsTable.id] }) {
                it[touchedAt] = at
                it[chapterKey] = key
            }
        }
        // Every pending removal of the user waits for the same end of reading.
        PendingRemovalsTable.update({ PendingRemovalsTable.userId eq userId }) { it[touchedAt] = at }
        Unit
    }

    override fun touchPendingRemovals(
        userId: String,
        at: Long,
    ) = db.write {
        PendingRemovalsTable.update({ PendingRemovalsTable.userId eq userId }) { it[touchedAt] = at }
        Unit
    }

    override fun cancelPendingRemoval(
        userId: String,
        chapter: ChapterIdentity,
    ) = db.write {
        // Opening any version of the chapter cancels the removals pending for its chapter key.
        val key = ChapterKeyLookup.key(chapter)
        val rows =
            listOfNotNull(pendingRow(userId, chapter)?.get(PendingRemovalsTable.id)) +
                key
                    ?.let {
                        PendingRemovalsTable
                            .selectAll()
                            .where { (PendingRemovalsTable.userId eq userId) and (PendingRemovalsTable.chapterKey eq it) }
                            .map { row -> row[PendingRemovalsTable.id] }
                    }.orEmpty()
        if (rows.isEmpty()) return@write
        val ids = rows.distinct()
        PendingRemovalsTable.deleteWhere { PendingRemovalsTable.id inList ids }
        Unit
    }

    override fun takePendingRemovals(userId: String): List<ChapterIdentity> =
        db.write {
            val rows =
                PendingRemovalsTable
                    .selectAll()
                    .where { PendingRemovalsTable.userId eq userId }
                    .orderBy(PendingRemovalsTable.id to SortOrder.ASC)
                    .toList()
            if (rows.isEmpty()) return@write emptyList()
            val ids = rows.map { it[PendingRemovalsTable.id] }
            PendingRemovalsTable.deleteWhere { PendingRemovalsTable.id inList ids }
            rows.map {
                ChapterIdentity(it[PendingRemovalsTable.sourceId], it[PendingRemovalsTable.mangaId], it[PendingRemovalsTable.chapterId])
            }
        }

    override fun idleRemovalUsers(before: Long): Set<String> =
        db.read {
            PendingRemovalsTable
                .selectAll()
                .where { PendingRemovalsTable.touchedAt less before }
                .mapTo(mutableSetOf()) { it[PendingRemovalsTable.userId] }
        }

    override fun downloadSettings(): AutomaticDownloadSettings = db.read { loadDownloadSettings() }

    override fun saveDownloadSettings(value: AutomaticDownloadSettings): AutomaticDownloadSettings =
        db.write {
            row()
            LibraryAutomationSettingsTable.update({ LibraryAutomationSettingsTable.id eq 1 }) {
                it[downloadNew] = value.downloadNew.bit()
                it[skipDuplicates] = value.skipDuplicates.bit()
            }
            loadDownloadSettings()
        }

    override fun readaheadSettings(): ReadaheadSettings =
        db.read {
            val row = row()
            ReadaheadSettings(
                row[LibraryAutomationSettingsTable.readaheadCount],
                row[LibraryAutomationSettingsTable.readaheadOnline] == 1,
                row[LibraryAutomationSettingsTable.readaheadSkipRead] == 1,
            )
        }

    override fun saveReadaheadSettings(value: ReadaheadSettings): ReadaheadSettings =
        db.write {
            LibraryAutomationSettingsTable.update({ LibraryAutomationSettingsTable.id eq 1 }) {
                it[readaheadCount] = value.count
                it[readaheadOnline] = value.includeOnline.bit()
                it[readaheadSkipRead] = value.skipRead.bit()
            }
            value
        }

    override fun removalSettings(): AutomaticRemovalSettings = db.read { loadRemovalSettings() }

    override fun saveRemovalSettings(value: AutomaticRemovalSettings): AutomaticRemovalSettings =
        db.write {
            if (value.users.any { user -> !UsersTable.selectAll().where { UsersTable.publicId eq user }.any() }) {
                throw AccountFailure(AccountFailure.USER_NOT_FOUND)
            }
            row()
            LibraryAutomationSettingsTable.update({ LibraryAutomationSettingsTable.id eq 1 }) {
                it[removeAfterMarkedRead] = value.afterMarkedRead.bit()
                it[removeAfterReading] = value.afterReading.name
                it[removeOffset] = value.offset
                it[trackerMayRemove] = value.trackerMayRemove.bit()
                it[removeUnavailable] = value.removeUnavailable.bit()
                it[removalDisabledReason] = null
            }
            RemovalRuleUsersTable.deleteAll()
            RemovalRuleUsersTable.batchInsert(value.users.distinct(), shouldReturnGeneratedValues = false) { user ->
                this[RemovalRuleUsersTable.userId] = user
            }
            loadRemovalSettings()
        }

    override fun disableRemovalWithoutUsers(): Boolean =
        db.write {
            val row = row()
            if (row[LibraryAutomationSettingsTable.removeAfterReading] != RemovalMode.USERS.name ||
                RemovalRuleUsersTable.selectAll().count() > 0
            ) {
                return@write false
            }
            LibraryAutomationSettingsTable.update({ LibraryAutomationSettingsTable.id eq 1 }) {
                it[removeAfterReading] = RemovalMode.DISABLED.name
                it[removalDisabledReason] = AutomaticRemovalSettings.USER_LIST_EMPTY
            }
            true
        }

    override fun discovery(id: String): ChapterDiscovery? =
        db.read {
            ChapterDiscoveriesTable
                .selectAll()
                .where { ChapterDiscoveriesTable.discoveryId eq id }
                .singleOrNull()
                ?.let { load(listOf(it)).single() }
        }

    override fun pendingDiscoveries(): List<ChapterDiscovery> =
        db.read {
            load(
                ChapterDiscoveriesTable
                    .selectAll()
                    .where { ChapterDiscoveriesTable.automationState eq PENDING }
                    .orderBy(ChapterDiscoveriesTable.discoveredAt to SortOrder.ASC, ChapterDiscoveriesTable.id to SortOrder.ASC)
                    .toList(),
            )
        }

    private fun load(pending: List<ResultRow>): List<ChapterDiscovery> {
        if (pending.isEmpty()) return emptyList()
        val byDiscovery =
            ChapterDiscoveryItemsTable
                .selectAll()
                .where { ChapterDiscoveryItemsTable.discoveryId inList pending.map { it[ChapterDiscoveriesTable.discoveryId] } }
                .orderBy(ChapterDiscoveryItemsTable.id to SortOrder.ASC)
                .groupBy { it[ChapterDiscoveryItemsTable.discoveryId] }
        return pending.map { discovery ->
            val discoveryId = discovery[ChapterDiscoveriesTable.discoveryId]
            val libraryId = discovery[ChapterDiscoveriesTable.libraryId]
            val listed =
                ServerLibraryChaptersTable
                    .selectAll()
                    .where { ServerLibraryChaptersTable.libraryId eq libraryId }
                    .orderBy(ServerLibraryChaptersTable.position to SortOrder.ASC)
                    .associate { it[ServerLibraryChaptersTable.chapterId] to it[ServerLibraryChaptersTable.chapterJson] }
            ChapterDiscovery(
                discoveryId,
                libraryId,
                DiscoveryOrigin.valueOf(discovery[ChapterDiscoveriesTable.origin]),
                discovery[ChapterDiscoveriesTable.runId],
                discovery[ChapterDiscoveriesTable.discoveredAt],
                byDiscovery[discoveryId].orEmpty().mapNotNull { item ->
                    listed[item[ChapterDiscoveryItemsTable.chapterId]]?.let { json ->
                        CatalogJson
                            .chapter(json)
                            .withCanonicalNumber(ChapterNumber.parseCanonical(item[ChapterDiscoveryItemsTable.numberCanonical]))
                    }
                },
            )
        }
    }

    override fun handled(
        discoveryId: String,
        outcomes: Map<String, Pair<DiscoveryOutcome, String?>>,
    ) = db.write {
        val discovery =
            ChapterDiscoveriesTable.selectAll().where { ChapterDiscoveriesTable.discoveryId eq discoveryId }.singleOrNull()
                ?: return@write
        val rows =
            ChapterDiscoveryItemsTable
                .selectAll()
                .where { ChapterDiscoveryItemsTable.discoveryId eq discoveryId }
                .orderBy(ChapterDiscoveryItemsTable.id to SortOrder.ASC)
                .toList()
        for (row in rows) {
            val (outcome, jobId) = outcomes[row[ChapterDiscoveryItemsTable.chapterId]] ?: (DiscoveryOutcome.SKIPPED_SOURCE to null)
            ChapterDiscoveryItemsTable.update({ ChapterDiscoveryItemsTable.id eq row[ChapterDiscoveryItemsTable.id] }) {
                it[ChapterDiscoveryItemsTable.outcome] = outcome.name
                it[ChapterDiscoveryItemsTable.jobId] = jobId
            }
        }
        ChapterDiscoveriesTable.update({ ChapterDiscoveriesTable.id eq discovery[ChapterDiscoveriesTable.id] }) {
            it[automationState] = DONE
        }
        Unit
    }

    private fun pendingRow(
        userId: String,
        chapter: ChapterIdentity,
    ): ResultRow? =
        PendingRemovalsTable
            .selectAll()
            .where {
                (PendingRemovalsTable.userId eq userId) and (PendingRemovalsTable.sourceId eq chapter.sourceId) and
                    (PendingRemovalsTable.mangaId eq chapter.mangaId) and (PendingRemovalsTable.chapterId eq chapter.chapterId)
            }.singleOrNull()

    private fun loadDownloadSettings(): AutomaticDownloadSettings =
        row().let {
            AutomaticDownloadSettings(
                it[LibraryAutomationSettingsTable.downloadNew] == 1,
                it[LibraryAutomationSettingsTable.skipDuplicates] == 1,
            )
        }

    private fun loadRemovalSettings(): AutomaticRemovalSettings {
        val row = row()
        return AutomaticRemovalSettings(
            row[LibraryAutomationSettingsTable.removeAfterMarkedRead] == 1,
            RemovalMode.valueOf(row[LibraryAutomationSettingsTable.removeAfterReading]),
            row[LibraryAutomationSettingsTable.removeOffset],
            RemovalRuleUsersTable.selectAll().map { it[RemovalRuleUsersTable.userId] }.sorted(),
            row[LibraryAutomationSettingsTable.trackerMayRemove] == 1,
            row[LibraryAutomationSettingsTable.removeUnavailable] == 1,
            row[LibraryAutomationSettingsTable.removalDisabledReason],
        )
    }

    private fun row(): ResultRow = LibraryAutomationSettingsTable.selectAll().where { LibraryAutomationSettingsTable.id eq 1 }.single()

    private companion object {
        const val PENDING = "PENDING"
        const val DONE = "DONE"
    }
}
