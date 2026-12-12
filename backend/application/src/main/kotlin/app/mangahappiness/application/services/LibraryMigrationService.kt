package app.mangahappiness.application.services

import app.mangahappiness.application.SourceFailure
import app.mangahappiness.application.models.MigrationChoice
import app.mangahappiness.application.models.MigrationPage
import app.mangahappiness.application.repositories.LibraryRepository
import app.mangahappiness.application.stores.SourceInstallationStore
import app.mangahappiness.domain.models.catalog.Chapter
import app.mangahappiness.domain.models.library.LibraryEntry
import app.mangahappiness.domain.models.source.lifecycle.SourceInstallation
import app.mangahappiness.domain.services.LibraryMigrationBusinessService
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

/** Selection references stay server-side and expire independently of the general discovery cache. */
class LibraryMigrationService(
    private val library: LibraryRepository,
    private val installations: SourceInstallationStore,
    private val sources: SourceService,
    private val now: () -> Long = System::currentTimeMillis,
    private val nextId: () -> String = { UUID.randomUUID().toString() },
    private val ttlMillis: Long = 600_000,
    private val covers: LibraryCoverService? = null,
    /** Called after a committed migration with the previous and the new chapter lists. */
    private val migrated: (List<Chapter>, List<Chapter>) -> Unit = { _, _ -> },
) {
    private data class Selection(
        val libraryId: String,
        val bindingRevision: Long,
        val choice: MigrationChoice,
        val expiresAt: Long,
    )

    private data class Search(
        val cancelled: AtomicBoolean = AtomicBoolean(false),
    )

    private val selections = ConcurrentHashMap<String, Selection>()
    private val searches = ConcurrentHashMap<String, Search>()

    fun targets(libraryId: String): List<SourceInstallation> {
        val entry = entry(libraryId)
        return installations.installations().filter { LibraryMigrationBusinessService.isEligibleTarget(entry, it) }
    }

    fun search(
        libraryId: String,
        expectedBindingRevision: Long,
        sourceId: String,
        query: String,
        page: Int,
        requestId: String,
    ): MigrationPage {
        if (page < 1 || query.length > 4096 || !Regex("[A-Za-z0-9_.:-]{1,128}").matches(requestId)) throw SourceFailure("INVALID_ARGUMENT")
        SearchQueries.requireQuery(query)
        val entry = entry(libraryId)
        if (entry.bindingRevision != expectedBindingRevision) throw SourceFailure("STALE_LIBRARY_BINDING")
        val target = targets(libraryId).firstOrNull { it.sourceId == sourceId } ?: throw SourceFailure("MIGRATION_TARGET_UNAVAILABLE")
        purge()
        if (searches.size >= 16) throw SourceFailure("MIGRATION_CAPACITY", true)
        val search = Search()
        if (searches.putIfAbsent(requestId, search) != null) throw SourceFailure("SOURCE_OPERATION_CONFLICT")
        try {
            val result = sources.searchMigration(sourceId, page, query, requestId)
            if (search.cancelled.get()) throw SourceFailure("CANCELLED")
            if (entry(libraryId).bindingRevision != expectedBindingRevision) throw SourceFailure("STALE_LIBRARY_BINDING")
            if (installations.installation(sourceId)?.revision != target.revision) throw SourceFailure("STALE_SOURCE_REVISION")
            if (result.items.size > 1000 || selections.size + result.items.size > 2048) throw SourceFailure("MIGRATION_CAPACITY", true)
            val choices =
                result.items.map { manga ->
                    if (manga.reference.sourceId != sourceId) throw SourceFailure("INVALID_REFERENCE")
                    val choice = MigrationChoice(nextId(), manga, sourceId, target.revision)
                    selections[choice.id] = Selection(libraryId, expectedBindingRevision, choice, now() + ttlMillis)
                    choice
                }
            return MigrationPage(choices, result.page, result.hasNextPage)
        } finally {
            searches.remove(requestId, search)
        }
    }

    fun cancelSearch(requestId: String) {
        val active = searches[requestId] ?: return
        active.cancelled.set(true)
        sources.cancelDiscovery(requestId)
    }

    fun confirm(
        libraryId: String,
        expectedBindingRevision: Long,
        selectionId: String,
    ): LibraryEntry {
        purge()
        val selection = selections[selectionId] ?: throw SourceFailure("MIGRATION_SELECTION_EXPIRED", true)
        if (selection.libraryId != libraryId ||
            selection.bindingRevision != expectedBindingRevision
        ) {
            throw SourceFailure("STALE_LIBRARY_BINDING")
        }
        val current = entry(libraryId)
        if (current.bindingRevision != expectedBindingRevision) throw SourceFailure("STALE_LIBRARY_BINDING")
        val target = installations.installation(selection.choice.sourceId)
        if (target == null || target.revision != selection.choice.sourceRevision ||
            !LibraryMigrationBusinessService.isEligibleTarget(current, target)
        ) {
            throw SourceFailure("MIGRATION_TARGET_UNAVAILABLE")
        }
        val snapshot = sources.migrationDetails(selection.choice.manga.reference)
        val updated = library.migrate(libraryId, expectedBindingRevision, snapshot, target.revision)
        selections.remove(selectionId, selection)
        covers?.captureQuietly(updated.libraryId)
        runCatching { migrated(current.snapshot.details.chapters, updated.snapshot.details.chapters) }
        return updated
    }

    private fun entry(id: String): LibraryEntry = library.entryById(id) ?: throw SourceFailure("LIBRARY_NOT_FOUND")

    private fun purge() {
        selections.entries.removeIf { now() >= it.value.expiresAt }
    }
}
