package app.mangahappiness.infrastructure.storage.exposed.adapters

import app.mangahappiness.application.SourceFailure
import app.mangahappiness.application.models.LibraryCandidate
import app.mangahappiness.application.models.SnapshotRefresh
import app.mangahappiness.application.repositories.LibraryRepository
import app.mangahappiness.application.stores.CatalogCacheSettingsStore
import app.mangahappiness.application.stores.WorkClassificationStore
import app.mangahappiness.domain.models.catalog.CatalogCacheSettings
import app.mangahappiness.domain.models.catalog.CatalogSnapshot
import app.mangahappiness.domain.models.catalog.MangaDetails
import app.mangahappiness.domain.models.catalog.MangaIdentity
import app.mangahappiness.domain.models.library.CheckIntervalMode
import app.mangahappiness.domain.models.library.DiscoveryOrigin
import app.mangahappiness.domain.models.library.LibraryChapter
import app.mangahappiness.domain.models.library.LibraryEntry
import app.mangahappiness.domain.models.library.WorkCheckSchedule
import app.mangahappiness.domain.models.library.WorkMetadata
import app.mangahappiness.domain.models.library.WorkMetadataEdit
import app.mangahappiness.domain.models.library.WorkNsfw
import app.mangahappiness.domain.models.library.WorkTitle
import app.mangahappiness.domain.models.source.lifecycle.InstallationStatus
import app.mangahappiness.domain.models.source.lifecycle.SourceOperationKind
import app.mangahappiness.domain.services.ChapterIntervalBusinessService
import app.mangahappiness.domain.services.WorkNsfwBusinessService
import app.mangahappiness.domain.services.WorkTitleBusinessService
import app.mangahappiness.infrastructure.json.JsonValues
import app.mangahappiness.infrastructure.storage.CatalogJson
import app.mangahappiness.infrastructure.storage.exposed.BusinessDatabase
import app.mangahappiness.infrastructure.storage.exposed.tables.CatalogCacheSettingsTable
import app.mangahappiness.infrastructure.storage.exposed.tables.JobsTable
import app.mangahappiness.infrastructure.storage.exposed.tables.ServerDefaultCategoriesTable
import app.mangahappiness.infrastructure.storage.exposed.tables.ServerLibraryAliasesTable
import app.mangahappiness.infrastructure.storage.exposed.tables.ServerLibraryCoversTable
import app.mangahappiness.infrastructure.storage.exposed.tables.ServerLibraryEntriesTable
import app.mangahappiness.infrastructure.storage.exposed.tables.ServerLibraryEntryCategoriesTable
import app.mangahappiness.infrastructure.storage.exposed.tables.SourceAdmissionBarriersTable
import app.mangahappiness.infrastructure.storage.exposed.tables.SourceInstallationsTable
import app.mangahappiness.infrastructure.storage.exposed.tables.UserLibraryPreferencesTable
import app.mangahappiness.infrastructure.storage.exposed.tables.WorkClassificationSettingsTable
import app.mangahappiness.infrastructure.storage.field
import app.mangahappiness.infrastructure.storage.scalar
import kotlinx.serialization.json.JsonNull
import org.jetbrains.exposed.v1.core.Expression
import org.jetbrains.exposed.v1.core.JoinType
import org.jetbrains.exposed.v1.core.Op
import org.jetbrains.exposed.v1.core.ResultRow
import org.jetbrains.exposed.v1.core.SortOrder
import org.jetbrains.exposed.v1.core.and
import org.jetbrains.exposed.v1.core.booleanLiteral
import org.jetbrains.exposed.v1.core.coalesce
import org.jetbrains.exposed.v1.core.eq
import org.jetbrains.exposed.v1.core.inList
import org.jetbrains.exposed.v1.core.isNull
import org.jetbrains.exposed.v1.core.neq
import org.jetbrains.exposed.v1.core.or
import org.jetbrains.exposed.v1.core.plus
import org.jetbrains.exposed.v1.core.statements.UpdateBuilder
import org.jetbrains.exposed.v1.jdbc.batchInsert
import org.jetbrains.exposed.v1.jdbc.deleteWhere
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.select
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.jetbrains.exposed.v1.jdbc.update
import org.jetbrains.exposed.v1.jdbc.upsert
import java.time.Instant
import java.time.ZoneId
import java.util.UUID

internal class LibraryPersistenceAdapter(
    private val db: BusinessDatabase,
    private val now: () -> Long = System::currentTimeMillis,
    private val revision: () -> String = { UUID.randomUUID().toString() },
    private val chapters: LibraryChapterRecords? = null,
    private val checkZone: ZoneId = ZoneId.systemDefault(),
    errorEvents: LibraryUpdateErrorEvents = LibraryUpdateErrorEvents(db),
    private val folderEvents: WorkFolderEvents = WorkFolderEvents(db),
) : LibraryRepository,
    CatalogCacheSettingsStore,
    WorkClassificationStore {
    private val updateErrors = LibraryUpdateErrorRecords(errorEvents)

    override fun library(): List<LibraryEntry> =
        db.read {
            val rows =
                ServerLibraryEntriesTable
                    .selectAll()
                    .orderBy(ServerLibraryEntriesTable.addedAt to SortOrder.ASC, ServerLibraryEntriesTable.libraryId to SortOrder.ASC)
                    .toList()
            val lists = chapters?.loadAll(rows.map { it[ServerLibraryEntriesTable.libraryId] }).orEmpty()
            val installed = installedNsfw()
            val titles = WorkTitleRecords.loadAll(rows.map { it[ServerLibraryEntriesTable.libraryId] })
            rows.map { row ->
                val id = row[ServerLibraryEntriesTable.libraryId]
                libraryEntryOf(row, lists[id].orEmpty(), installed, titles[id].orEmpty())
            }
        }

    override fun candidates(): List<LibraryCandidate> = db.read { libraryCandidates(null) }

    override fun entriesById(libraryIds: Collection<String>): Map<String, LibraryEntry> =
        if (libraryIds.isEmpty()) {
            emptyMap()
        } else {
            db.read { loadEntries(libraryIds) }
        }

    override fun entriesByWork(works: Set<MangaIdentity>): Map<MangaIdentity, LibraryEntry> {
        if (works.isEmpty()) return emptyMap()
        return db.read {
            val ids = mutableMapOf<MangaIdentity, String>()
            for (chunk in works.map(MangaIdentity::mangaId).distinct().chunked(400)) {
                ServerLibraryAliasesTable.selectAll().where { ServerLibraryAliasesTable.mangaId inList chunk }.forEach { row ->
                    val work = MangaIdentity(row[ServerLibraryAliasesTable.sourceId], row[ServerLibraryAliasesTable.mangaId])
                    if (work in works) ids[work] = row[ServerLibraryAliasesTable.libraryId]
                }
                ServerLibraryEntriesTable.selectAll().where { ServerLibraryEntriesTable.mangaId inList chunk }.forEach { row ->
                    val work =
                        MangaIdentity(
                            checkNotNull(row[ServerLibraryEntriesTable.sourceId]),
                            checkNotNull(row[ServerLibraryEntriesTable.mangaId]),
                        )
                    if (work in works) ids[work] = row[ServerLibraryEntriesTable.libraryId]
                }
            }
            val entries = loadEntries(ids.values.toSet())
            ids.mapNotNull { (work, id) -> entries[id]?.let { work to it } }.toMap()
        }
    }

    private fun loadEntries(libraryIds: Collection<String>): Map<String, LibraryEntry> {
        val installed = installedNsfw()
        return libraryIds
            .chunked(400)
            .flatMap { chunk ->
                val rows = ServerLibraryEntriesTable.selectAll().where { ServerLibraryEntriesTable.libraryId inList chunk }.toList()
                val lists = chapters?.loadAll(chunk).orEmpty()
                val titles = WorkTitleRecords.loadAll(chunk)
                rows.map { row ->
                    val id = row[ServerLibraryEntriesTable.libraryId]
                    id to libraryEntryOf(row, lists[id].orEmpty(), installed, titles[id].orEmpty())
                }
            }.toMap()
    }

    override fun entry(identity: MangaIdentity): LibraryEntry? = db.read { binding(identity)?.let(::domain) }

    override fun entryById(libraryId: String): LibraryEntry? = db.read { byLibraryId(libraryId)?.let(::domain) }

    private fun domain(row: ResultRow): LibraryEntry =
        libraryEntryOf(row, chapters?.load(row[ServerLibraryEntriesTable.libraryId]).orEmpty())

    override fun resolve(
        sourceSegment: String,
        idSegment: String,
    ): LibraryEntry? =
        db.read {
            byLibraryId(idSegment)?.let(::domain)
                ?: alias(sourceSegment, idSegment)?.let { libraryId -> byLibraryId(libraryId)?.let(::domain) }
        }

    override fun add(snapshot: CatalogSnapshot): LibraryEntry =
        db.write {
            val identity = snapshot.validatedIdentity()
            binding(identity)?.let {
                val libraryId = it[ServerLibraryEntriesTable.libraryId]
                ReaderWorkPreferenceKeys.toEntry(identity.sourceId, identity.mangaId, libraryId)
                TrackerLinkKeys.toEntry(identity.sourceId, identity.mangaId, libraryId)
                return@write domain(it)
            }
            requireAvailable(identity.sourceId)
            val classification = WorkNsfwBusinessService.admitted(propagates(), installedNsfw(identity.sourceId))
            val addedAt = now()
            var id: String
            do {
                id = "mh-" + libraryUlid(addedAt)
            } while (byLibraryId(id) != null || aliasNamesManga(id))
            val value = LibraryEntry(identity, snapshot, addedAt, revision(), id)
            ServerLibraryEntriesTable.insert {
                it[libraryId] = id
                it[sourceId] = identity.sourceId
                it[mangaId] = identity.mangaId
                it[bindingRevision] = value.bindingRevision
                it[sourceRevision] = snapshot.details.sourceRevision
                it[ServerLibraryEntriesTable.addedAt] = value.addedAt
                it[membershipRevision] = value.membershipRevision
                it.writeSnapshot(snapshot.details, null)
                it[obtainedAt] = snapshot.obtainedAt
                it[chaptersObtainedAt] = snapshot.chaptersObtainedAt
                it[checkMode] = "AUTO"
                it[checkFixedDays] = null
                it[checkIntervalDays] = null
                it[predictedReleaseDate] = null
                it[removalPending] = false
                it[nsfw] = classification.stored
                it[keptTitle] = null
                it[keptDescription] = null
                it[metadataRevision] = 1
            }
            WorkTitleRecords.save(id, WorkTitleBusinessService.fromSource(emptyList(), snapshot.details.manga))
            applyServerDefaults(id)
            val baseline = chapters?.baseline(id, snapshot.details, snapshot.chaptersObtainedAt ?: snapshot.obtainedAt).orEmpty()
            planCheck(id, baseline)
            if (alias(identity.sourceId, identity.mangaId) == null) {
                ServerLibraryAliasesTable.insert {
                    it[sourceId] = identity.sourceId
                    it[mangaId] = identity.mangaId
                    it[libraryId] = id
                }
            }
            linkUnattachedJobs(id, identity.sourceId, identity.mangaId)
            DownloadedChapterRecords.link(id, identity.sourceId, identity.mangaId)
            if (WorkFolderRecords.adopt(identity, id, snapshot.details.manga.title)) folderEvents.changed()
            ReaderWorkPreferenceKeys.toEntry(identity.sourceId, identity.mangaId, id)
            TrackerLinkKeys.toEntry(identity.sourceId, identity.mangaId, id)
            val optedIn =
                UserLibraryPreferencesTable
                    .select(UserLibraryPreferencesTable.userId)
                    .where { UserLibraryPreferencesTable.autoAdd eq true }
                    .map { it[UserLibraryPreferencesTable.userId] }
            PersonalLinkRecords.linkAccounts(optedIn, id)
            domain(checkNotNull(byLibraryId(id)))
        }

    /**
     * Plans the predicted release date of [libraryId] from its durable [list], keeping its check
     * mode, in the transaction that replaces the list (admission, migration or any refresh), so the
     * forecast follows every new chapter.
     */
    private fun planCheck(
        libraryId: String,
        list: List<LibraryChapter>,
    ) {
        val row = checkNotNull(byLibraryId(libraryId))
        val current =
            WorkCheckSchedule(
                libraryId,
                CheckIntervalMode.valueOf(row[ServerLibraryEntriesTable.checkMode]),
                row[ServerLibraryEntriesTable.checkFixedDays],
                row[ServerLibraryEntriesTable.checkIntervalDays],
            )
        val schedule = ChapterIntervalBusinessService.plan(current, list, checkZone)
        ServerLibraryEntriesTable.update({ ServerLibraryEntriesTable.libraryId eq libraryId }) {
            it[checkIntervalDays] = schedule.intervalDays
            it[predictedReleaseDate] = schedule.predictedDate?.toString()
        }
    }

    /** A new entry takes the current default server categories, in the transaction that creates it. */
    private fun applyServerDefaults(libraryId: String) {
        val defaults = ServerDefaultCategoriesTable.selectAll().map { it[ServerDefaultCategoriesTable.categoryId] }.sorted()
        ServerLibraryEntryCategoriesTable.batchInsert(defaults, shouldReturnGeneratedValues = false) { categoryId ->
            this[ServerLibraryEntryCategoriesTable.libraryId] = libraryId
            this[ServerLibraryEntryCategoriesTable.categoryId] = categoryId
        }
    }

    override fun remove(identity: MangaIdentity) =
        db.write {
            binding(identity)?.let(::delete)
            Unit
        }

    override fun removeById(libraryId: String) =
        db.write {
            byLibraryId(libraryId)?.let(::delete)
            Unit
        }

    /** Reader customizations and tracker links follow the work to its active binding before the entry goes away. */
    private fun delete(entry: ResultRow) {
        val libraryId = entry[ServerLibraryEntriesTable.libraryId]
        val sourceId = entry[ServerLibraryEntriesTable.sourceId]
        val mangaId = entry[ServerLibraryEntriesTable.mangaId]
        ReaderWorkPreferenceKeys.toSource(libraryId, sourceId, mangaId)
        TrackerLinkKeys.toSource(libraryId, sourceId, mangaId)
        updateErrors.delete(libraryId)
        val key = entry[ServerLibraryEntriesTable.id]
        ServerLibraryEntriesTable.deleteWhere { ServerLibraryEntriesTable.id eq key }
    }

    /** Overridden so the write runs in this adapter's transaction, not through the interface default. */
    override fun updateSnapshot(
        identity: MangaIdentity,
        membershipRevision: String,
        snapshot: CatalogSnapshot,
    ): Boolean = refreshSnapshot(identity, membershipRevision, snapshot, DiscoveryOrigin.MANUAL, null).published

    override fun refreshSnapshot(
        identity: MangaIdentity,
        membershipRevision: String,
        snapshot: CatalogSnapshot,
        origin: DiscoveryOrigin,
        runId: String?,
    ): SnapshotRefresh =
        db.write {
            snapshot.validatedIdentity()
            val current = binding(identity) ?: return@write SnapshotRefresh(false)
            if (current[ServerLibraryEntriesTable.removalPending]) return@write SnapshotRefresh(false)
            val installedRevision = installation(identity.sourceId)?.get(SourceInstallationsTable.revision)
            if (installedRevision != snapshot.details.sourceRevision) return@write SnapshotRefresh(false)
            val stored = CatalogJson.details(current[ServerLibraryEntriesTable.snapshotJson])
            val libraryId = current[ServerLibraryEntriesTable.libraryId]
            val changed =
                ServerLibraryEntriesTable.update({
                    (ServerLibraryEntriesTable.libraryId eq libraryId) and
                        (ServerLibraryEntriesTable.membershipRevision eq membershipRevision)
                }) {
                    it.writeSnapshot(snapshot.details, current[ServerLibraryEntriesTable.keptTitle])
                    it[obtainedAt] = snapshot.obtainedAt
                    it[chaptersObtainedAt] = snapshot.chaptersObtainedAt
                    it[sourceRevision] = snapshot.details.sourceRevision
                } == 1
            if (!changed) return@write SnapshotRefresh(false)
            if (WorkTitleRecords.save(
                    libraryId,
                    WorkTitleBusinessService.fromSource(WorkTitleRecords.load(libraryId), snapshot.details.manga),
                )
            ) {
                advanceMetadata(libraryId)
            }
            // A refresh of the details alone keeps the time of the chapter list, and the work stays outdated.
            if (snapshot.chaptersObtainedAt != current[ServerLibraryEntriesTable.chaptersObtainedAt]) updateErrors.delete(libraryId)
            val discovery = chapters?.merge(libraryId, stored, snapshot.details, now(), origin, runId)
            chapters?.let { planCheck(libraryId, it.load(libraryId)) }
            SnapshotRefresh(true, discovery)
        }

    override fun migrate(
        libraryId: String,
        expectedBindingRevision: Long,
        snapshot: CatalogSnapshot,
        targetInstallationRevision: String,
        keptTitle: String?,
        keptDescription: String?,
        keepCover: Boolean,
    ): LibraryEntry =
        db.write {
            val identity = snapshot.validatedIdentity()
            val current = byLibraryId(libraryId) ?: throw SourceFailure("LIBRARY_NOT_FOUND")
            if (current[ServerLibraryEntriesTable.removalPending]) throw SourceFailure("LIBRARY_REMOVAL_PENDING")
            if (current[ServerLibraryEntriesTable.bindingRevision] != expectedBindingRevision) {
                throw SourceFailure("STALE_LIBRARY_BINDING")
            }
            val installed = installation(identity.sourceId)
            if (installed == null || installed[SourceInstallationsTable.revision] != targetInstallationRevision ||
                installed[SourceInstallationsTable.status] != InstallationStatus.READY.name ||
                snapshot.details.sourceRevision != targetInstallationRevision
            ) {
                throw SourceFailure("STALE_SOURCE_REVISION")
            }
            requireAvailable(identity.sourceId)
            val conflict = binding(identity)
            if (conflict != null && conflict[ServerLibraryEntriesTable.libraryId] != libraryId) {
                throw SourceFailure("LIBRARY_BINDING_CONFLICT")
            }
            val membership = revision()
            val changed =
                ServerLibraryEntriesTable.update({
                    (ServerLibraryEntriesTable.libraryId eq libraryId) and
                        (ServerLibraryEntriesTable.bindingRevision eq expectedBindingRevision)
                }) {
                    it[sourceId] = identity.sourceId
                    it[mangaId] = identity.mangaId
                    it[bindingRevision] = bindingRevision + 1L
                    it[sourceRevision] = targetInstallationRevision
                    it[ServerLibraryEntriesTable.keptTitle] = keptTitle
                    it[ServerLibraryEntriesTable.keptDescription] = keptDescription
                    it[metadataRevision] = metadataRevision + 1L
                    it.writeSnapshot(snapshot.details, keptTitle)
                    it[obtainedAt] = snapshot.obtainedAt
                    it[chaptersObtainedAt] = snapshot.chaptersObtainedAt
                    it[membershipRevision] = membership
                }
            if (changed != 1) throw SourceFailure("STALE_LIBRARY_BINDING")
            updateErrors.delete(libraryId)
            // The work keeps its folder, which follows the name the person chose for the work, and the
            // chapters downloaded from the new source before it was in the library join it.
            val title = keptTitle ?: snapshot.details.manga.title
            val titles = WorkTitleBusinessService.fromSource(WorkTitleRecords.load(libraryId), snapshot.details.manga)
            WorkTitleRecords.save(libraryId, WorkTitleBusinessService.renamed(titles, current[ServerLibraryEntriesTable.title], title))
            ServerLibraryCoversTable.update({ ServerLibraryCoversTable.libraryId eq libraryId }) { it[chosen] = keepCover }
            WorkFolderRecords.retitle(libraryId, title)
            DownloadedChapterRecords.link(libraryId, identity.sourceId, identity.mangaId)
            WorkFolderRecords.adopt(identity, libraryId, title)
            folderEvents.changed()
            chapters?.baseline(libraryId, snapshot.details, snapshot.chaptersObtainedAt ?: snapshot.obtainedAt)?.let { baseline ->
                planCheck(libraryId, baseline)
            }
            domain(checkNotNull(byLibraryId(libraryId)))
        }

    override fun editMetadata(
        libraryId: String,
        expectedRevision: Long,
        edit: WorkMetadataEdit,
    ): LibraryEntry =
        db.write {
            WorkTitleBusinessService.validate(edit)
            val current = byLibraryId(libraryId) ?: throw SourceFailure("LIBRARY_NOT_FOUND")
            if (current[ServerLibraryEntriesTable.removalPending]) throw SourceFailure("LIBRARY_REMOVAL_PENDING")
            if (current[ServerLibraryEntriesTable.metadataRevision] != expectedRevision) throw SourceFailure("STALE_WORK_METADATA")
            val source = CatalogJson.details(current[ServerLibraryEntriesTable.snapshotJson]).manga
            val chosen = edit.title?.trim()
            val before = current[ServerLibraryEntriesTable.title]
            val after = chosen ?: source.title
            WorkTitleRecords.save(
                libraryId,
                WorkTitleBusinessService.edited(WorkTitleRecords.load(libraryId), source, before, after, edit),
            )
            ServerLibraryEntriesTable.update({ ServerLibraryEntriesTable.libraryId eq libraryId }) {
                it[keptTitle] = chosen
                it[keptDescription] = edit.description?.let { text -> text.ifBlank { "" } }
                it[title] = after
            }
            advanceMetadata(libraryId)
            if (after != before) {
                WorkFolderRecords.retitle(libraryId, after)
                folderEvents.changed()
            }
            domain(checkNotNull(byLibraryId(libraryId)))
        }

    private fun advanceMetadata(libraryId: String) {
        ServerLibraryEntriesTable.update({ ServerLibraryEntriesTable.libraryId eq libraryId }) {
            it[metadataRevision] = metadataRevision + 1L
        }
    }

    /**
     * Fills, in short transactions of [batch] works, the release date of every chapter stored
     * without one, from the stored source data and without querying any source; answers how many
     * works it filled.
     */
    fun fillReleaseDates(batch: Int = 50): Int {
        val records = chapters ?: return 0
        var filled = 0
        while (true) {
            val works = db.read { records.withoutReleaseDates(batch) }
            if (works.isEmpty()) return filled
            works.forEach { libraryId -> db.write { records.fillReleaseDates(libraryId) } }
            filled += works.size
        }
    }

    /**
     * Gives back their chapter to the downloads of works migrated by an earlier version, whose keys
     * their lists no longer have: the listed chapter of the same number. In one short transaction
     * per work, without reading files; answers how many works it looked at.
     */
    fun alignDownloads(): Int {
        val works = db.read { DownloadedChapterRecords.unaligned() }
        works.forEach { libraryId -> db.write { DownloadedChapterRecords.align(libraryId) } }
        return works.size
    }

    override fun propagateSourceNsfw(): Boolean = db.read { propagates() }

    override fun savePropagateSourceNsfw(propagate: Boolean) =
        db.write {
            WorkClassificationSettingsTable.upsert {
                it[id] = 1
                it[propagateSourceNsfw] = propagate
            }
            Unit
        }

    override fun classify(
        libraryId: String,
        expected: WorkNsfw,
        value: WorkNsfw,
    ): Boolean =
        db.write {
            byLibraryId(libraryId) ?: throw SourceFailure("LIBRARY_NOT_FOUND")
            val current =
                expected.stored?.let { ServerLibraryEntriesTable.nsfw eq it } ?: ServerLibraryEntriesTable.nsfw.isNull()
            ServerLibraryEntriesTable.update({ (ServerLibraryEntriesTable.libraryId eq libraryId) and current }) {
                it[nsfw] = value.stored
            } == 1
        }

    override fun disableAll(): Int =
        db.write {
            ServerLibraryEntriesTable.update({ ServerLibraryEntriesTable.nsfw.isNull() or (ServerLibraryEntriesTable.nsfw neq false) }) {
                it[nsfw] = false
            }
        }

    private fun propagates(): Boolean =
        WorkClassificationSettingsTable
            .selectAll()
            .where { WorkClassificationSettingsTable.id eq 1 }
            .singleOrNull()
            ?.get(WorkClassificationSettingsTable.propagateSourceNsfw) ?: true

    override fun catalogCacheSettings(): CatalogCacheSettings =
        db.read {
            val row = CatalogCacheSettingsTable.selectAll().where { CatalogCacheSettingsTable.id eq 1 }.single()
            CatalogCacheSettings(row[CatalogCacheSettingsTable.searchTtlMinutes], row[CatalogCacheSettingsTable.detailsTtlMinutes])
        }

    override fun saveCatalogCacheSettings(settings: CatalogCacheSettings) =
        db.write {
            CatalogCacheSettingsTable.upsert {
                it[id] = 1
                it[searchTtlMinutes] = settings.searchTtlMinutes
                it[detailsTtlMinutes] = settings.detailsTtlMinutes
            }
            Unit
        }

    private fun byLibraryId(libraryId: String): ResultRow? =
        ServerLibraryEntriesTable.selectAll().where { ServerLibraryEntriesTable.libraryId eq libraryId }.singleOrNull()

    private fun binding(identity: MangaIdentity): ResultRow? =
        ServerLibraryEntriesTable
            .selectAll()
            .where { (ServerLibraryEntriesTable.sourceId eq identity.sourceId) and (ServerLibraryEntriesTable.mangaId eq identity.mangaId) }
            .singleOrNull()

    private fun alias(
        sourceId: String,
        mangaId: String,
    ): String? = LibraryWorks.aliasedLibraryId(sourceId, mangaId)

    private fun aliasNamesManga(mangaId: String): Boolean =
        ServerLibraryAliasesTable.selectAll().where { ServerLibraryAliasesTable.mangaId eq mangaId }.any()

    private fun installation(sourceId: String): ResultRow? =
        SourceInstallationsTable.selectAll().where { SourceInstallationsTable.sourceId eq sourceId }.singleOrNull()

    private fun linkUnattachedJobs(
        libraryId: String,
        sourceId: String,
        mangaId: String,
    ) {
        JobsTable.update({
            JobsTable.libraryId.isNull() and (JobsTable.sourceId eq sourceId) and (JobsTable.mangaId eq mangaId) and
                (JobsTable.errorCode.isNull() or (JobsTable.errorCode neq "SOURCE_UNINSTALLED"))
        }) {
            it[JobsTable.libraryId] = libraryId
        }
    }

    private fun requireAvailable(sourceId: String) {
        val kind =
            SourceAdmissionBarriersTable
                .selectAll()
                .where { SourceAdmissionBarriersTable.sourceId eq sourceId }
                .singleOrNull()
                ?.get(SourceAdmissionBarriersTable.kind)
        if (kind == SourceOperationKind.UNINSTALL.name) {
            throw SourceFailure("SOURCE_UNINSTALL_IN_PROGRESS")
        }
    }
}

private fun CatalogSnapshot.validatedIdentity(): MangaIdentity {
    val reference = details.manga.reference
    require(details.chapters.all { it.reference.sourceId == reference.sourceId && it.mangaId == reference.id })
    require(details.chapters.distinctBy { it.reference.id }.size == details.chapters.size)
    return MangaIdentity(reference.sourceId, reference.id)
}

/**
 * Writes [details], as the source gave them, as the stored snapshot with the columns searches read,
 * so they never parse it: the title is [keptTitle] when a person chose one.
 */
internal fun UpdateBuilder<*>.writeSnapshot(
    details: MangaDetails,
    keptTitle: String?,
) {
    this[ServerLibraryEntriesTable.snapshotJson] = CatalogJson.encodeDetails(details)
    this[ServerLibraryEntriesTable.title] = keptTitle ?: details.manga.title
    this[ServerLibraryEntriesTable.sourceCover] = hasSourceCover(details.manga.coverUrl)
}

/** Whether a work's source cover address names one: the snapshot's `coverUrl`, blank meaning none. */
internal fun hasSourceCover(coverUrl: String?): Boolean = coverUrl?.trim(' ')?.isNotEmpty() == true

/**
 * The entry of a `server_library_entries` row with its durable chapter list. The snapshot lists
 * the durable chapters that were not superseded, unavailable ones included; without a durable
 * list, the stored snapshot is used. This is the only place where the name and description a person
 * chose take the place of the source's, which stay in the entry's metadata.
 */
internal fun libraryEntryOf(
    row: ResultRow,
    durable: List<LibraryChapter> = emptyList(),
    installed: Map<String, Boolean>? = null,
    titles: List<WorkTitle> = WorkTitleRecords.load(row[ServerLibraryEntriesTable.libraryId]),
): LibraryEntry {
    val obtainedAt = row[ServerLibraryEntriesTable.obtainedAt]
    val source = CatalogJson.details(row[ServerLibraryEntriesTable.snapshotJson])
    val keptTitle = row[ServerLibraryEntriesTable.keptTitle]
    val keptDescription = row[ServerLibraryEntriesTable.keptDescription]
    val shown =
        source.manga.copy(
            title = keptTitle ?: source.manga.title,
            description = if (keptDescription == null) source.manga.description else keptDescription.ifEmpty { null },
            sourceTitle = source.manga.title.takeIf { keptTitle != null && keptTitle != it },
        )
    val stored = source.copy(manga = shown)
    val details = if (durable.isEmpty()) stored else stored.copy(chapters = durable.filterNot { it.superseded }.map { it.chapter })
    val snapshot = CatalogSnapshot(details, obtainedAt, row[ServerLibraryEntriesTable.chaptersObtainedAt])
    val reference = snapshot.details.manga.reference
    val chapters = durable.ifEmpty { details.chapters.map { LibraryChapter(it, obtainedAt, obtainedAt) } }
    val sourceId = row[ServerLibraryEntriesTable.sourceId]
    val mangaId = row[ServerLibraryEntriesTable.mangaId]
    return LibraryEntry(
        MangaIdentity(reference.sourceId, reference.id),
        snapshot,
        row[ServerLibraryEntriesTable.addedAt],
        row[ServerLibraryEntriesTable.membershipRevision],
        row[ServerLibraryEntriesTable.libraryId],
        sourceId?.let { MangaIdentity(it, checkNotNull(mangaId)) },
        row[ServerLibraryEntriesTable.bindingRevision],
        row[ServerLibraryEntriesTable.sourceRevision],
        chapters,
        WorkNsfw.of(row[ServerLibraryEntriesTable.nsfw]),
        sourceId?.let { if (installed == null) installedNsfw(it) else installed[it] },
        WorkMetadata(
            source.manga.title,
            source.manga.description,
            keptTitle != null,
            keptDescription != null,
            WorkTitleBusinessService.visible(titles, shown.title),
            row[ServerLibraryEntriesTable.metadataRevision],
        ),
    )
}

/** The `nsfw` each installed source declares, by source id, read inside the caller's transaction. */
internal fun installedNsfw(): Map<String, Boolean> =
    SourceInstallationsTable
        .select(SourceInstallationsTable.sourceId, SourceInstallationsTable.nsfw)
        .associate { it[SourceInstallationsTable.sourceId] to it[SourceInstallationsTable.nsfw] }

/** The `nsfw` the installed source [sourceId] declares, or null when it is not installed. */
internal fun installedNsfw(sourceId: String): Boolean? =
    SourceInstallationsTable
        .select(SourceInstallationsTable.nsfw)
        .where { SourceInstallationsTable.sourceId eq sourceId }
        .singleOrNull()
        ?.get(SourceInstallationsTable.nsfw)

/**
 * Whether a work is NSFW, in SQL: `COALESCE(entries.nsfw, installations.nsfw, false)` over
 * `server_library_entries LEFT JOIN source_installations` by source. The same rule as
 * `WorkNsfwBusinessService.effective`: an unbound work or an uninstalled source joins nothing.
 */
internal val effectiveWorkNsfw: Expression<Boolean> =
    coalesce(ServerLibraryEntriesTable.nsfw, SourceInstallationsTable.nsfw, booleanLiteral(false))

/**
 * Library candidates among the entries matching [where] (all when null), read inside the caller's transaction.
 * The title and source cover come from the stored snapshot, as `json_extract` read them: an
 * unbound entry reports the source `unknown` and never has a source cover, and a cover URL counts
 * only when it is not blank after trimming spaces. Whether each one is NSFW comes from [effectiveWorkNsfw].
 */
internal fun libraryCandidates(where: Op<Boolean>?): List<LibraryCandidate> {
    val names = WorkTitleRecords.searchable()
    return ServerLibraryEntriesTable
        .join(SourceInstallationsTable, JoinType.LEFT, ServerLibraryEntriesTable.sourceId, SourceInstallationsTable.sourceId)
        .select(
            ServerLibraryEntriesTable.libraryId,
            ServerLibraryEntriesTable.sourceId,
            ServerLibraryEntriesTable.title,
            ServerLibraryEntriesTable.sourceCover,
            effectiveWorkNsfw,
        ).let { query -> if (where == null) query else query.where { where } }
        .map { row ->
            // Columns only: a search never parses the works' snapshots.
            val sourceId = row[ServerLibraryEntriesTable.sourceId]
            LibraryCandidate(
                row[ServerLibraryEntriesTable.libraryId],
                sourceId ?: "unknown",
                row[ServerLibraryEntriesTable.title],
                sourceId != null && row[ServerLibraryEntriesTable.sourceCover],
                row[effectiveWorkNsfw],
                names[row[ServerLibraryEntriesTable.libraryId]].orEmpty(),
            )
        }
}
