package app.mangahappiness.application.services

import app.mangahappiness.application.QueueFailure
import app.mangahappiness.application.RunnerLeases
import app.mangahappiness.application.SourceFailure
import app.mangahappiness.application.SourceRuntime
import app.mangahappiness.application.models.LibraryCandidate
import app.mangahappiness.application.models.RuntimeState
import app.mangahappiness.application.models.SourceIdentity
import app.mangahappiness.application.models.SourceWorkState
import app.mangahappiness.application.repositories.LibraryRepository
import app.mangahappiness.application.stores.CatalogCacheSettingsStore
import app.mangahappiness.application.stores.ChapterCheckStore
import app.mangahappiness.application.stores.QueueStore
import app.mangahappiness.application.stores.SettingsStore
import app.mangahappiness.application.stores.SourceInstallationStore
import app.mangahappiness.application.stores.TransientCatalogStore
import app.mangahappiness.domain.models.catalog.CatalogCacheSettings
import app.mangahappiness.domain.models.catalog.CatalogContext
import app.mangahappiness.domain.models.catalog.CatalogPart
import app.mangahappiness.domain.models.catalog.CatalogSearch
import app.mangahappiness.domain.models.catalog.CatalogSnapshot
import app.mangahappiness.domain.models.catalog.Manga
import app.mangahappiness.domain.models.catalog.MangaDetails
import app.mangahappiness.domain.models.catalog.MangaIdentity
import app.mangahappiness.domain.models.catalog.MangaPage
import app.mangahappiness.domain.models.download.DownloadJob
import app.mangahappiness.domain.models.library.ChapterDiscovery
import app.mangahappiness.domain.models.library.DiscoveryOrigin
import app.mangahappiness.domain.models.library.LibraryEntry
import app.mangahappiness.domain.models.source.SourceDescriptor
import app.mangahappiness.domain.models.source.SourceFilter
import app.mangahappiness.domain.models.source.SourcePreference
import app.mangahappiness.domain.models.source.SourceReference
import app.mangahappiness.domain.models.source.lifecycle.InstallationStatus
import app.mangahappiness.domain.models.source.lifecycle.SourceOperationKind
import app.mangahappiness.domain.models.source.session.Intervention
import app.mangahappiness.domain.models.source.session.SourceSession
import app.mangahappiness.domain.services.CatalogBusinessService
import app.mangahappiness.domain.services.ChapterIntervalBusinessService
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

class SourceService(
    private val runtime: SourceRuntime,
    private val settings: SettingsStore,
    private val catalog: TransientCatalogStore,
    private val queue: QueueStore,
    private val now: () -> Long = System::currentTimeMillis,
    private val library: LibraryRepository,
    private val cacheSettings: CatalogCacheSettingsStore,
    private val installations: SourceInstallationStore? = null,
    private val covers: LibraryCoverService? = null,
    private val leases: RunnerLeases = RunnerLeases.NONE,
    private val checks: ChapterCheckStore? = null,
    private val zone: ZoneId = ZoneId.systemDefault(),
    private val searches: SearchQueue = SearchQueue(),
) : SelectionService {
    private val policyLock = Any()

    init {
        catalog.configure(cacheSettings.catalogCacheSettings())
    }

    fun catalogCacheSettings(): CatalogCacheSettings = cacheSettings.catalogCacheSettings()

    fun saveCatalogCacheSettings(
        value: CatalogCacheSettings,
        afterCommit: (() -> Unit) -> Unit = { it() },
    ): CatalogCacheSettings {
        cacheSettings.saveCatalogCacheSettings(value)
        afterCommit {
            synchronized(policyLock) { catalog.configure(cacheSettings.catalogCacheSettings()) }
        }
        return value
    }

    fun library(): List<LibraryEntry> = library.library()

    internal fun libraryCandidates(): List<LibraryCandidate> = library.candidates()

    internal fun libraryEntries(libraryIds: Collection<String>): Map<String, LibraryEntry> = library.entriesById(libraryIds)

    /** The library works of [works], by any identity they were ever bound to. */
    internal fun libraryEntriesByWork(works: Set<MangaIdentity>): Map<MangaIdentity, LibraryEntry> = library.entriesByWork(works)

    /** What the installed source [sourceId] declares as `nsfw`; null when it is not installed. */
    fun sourceNsfw(sourceId: String): Boolean? = installations?.installation(sourceId)?.source?.nsfw

    fun libraryMembershipById(libraryId: String): LibraryEntry? = library.entryById(libraryId)

    fun libraryEntryById(libraryId: String): LibraryEntry = library.entryById(libraryId) ?: throw SourceFailure("LIBRARY_NOT_FOUND")

    fun resolveLibrary(
        sourceSegment: String,
        idSegment: String,
    ): LibraryEntry = library.resolve(sourceSegment, idSegment) ?: throw SourceFailure("LIBRARY_NOT_FOUND")

    fun removeLibraryEntry(libraryId: String) {
        library.removeById(libraryId)
        covers?.remove(libraryId)
    }

    fun refreshLibraryEntry(
        libraryId: String,
        expectedBindingRevision: Long,
        part: CatalogPart,
        ifChaptersStale: Boolean = false,
    ): LibraryEntry {
        val entry = libraryEntryById(libraryId)
        if (entry.bindingRevision != expectedBindingRevision) throw SourceFailure("STALE_LIBRARY_BINDING")
        val requestedPart = if (ifChaptersStale) chapterRefreshPart(entry) ?: return entry else part
        val binding = entry.binding ?: throw SourceFailure("LIBRARY_SOURCE_UNKNOWN")
        loadDetails(entry.snapshot.details.manga.reference, true, requestedPart)
        return current(libraryId, binding, expectedBindingRevision)
    }

    /**
     * Refreshes the chapter list of a library work for a chapter check and returns the chapters it
     * discovered, or null when there were none. The whole details are loaded when the installed
     * source revision changed since the stored snapshot.
     */
    fun checkLibraryEntry(
        libraryId: String,
        origin: DiscoveryOrigin,
        runId: String?,
    ): ChapterDiscovery? {
        val entry = libraryEntryById(libraryId)
        val binding = entry.binding ?: throw SourceFailure("LIBRARY_SOURCE_UNKNOWN")
        val revision = installedRevision(binding.sourceId)
        val part = if (entry.snapshot.details.sourceRevision != revision) CatalogPart.ALL else CatalogPart.CHAPTERS
        var discovery: ChapterDiscovery? = null
        loadDetails(entry.snapshot.details.manga.reference, true, part, origin, runId) { discovery = it }
        return discovery
    }

    /**
     * Whether [entry] was last read with another revision of its source than the installed one, so its
     * opaque references may not be what this revision understands.
     */
    fun outdated(entry: LibraryEntry): Boolean {
        val binding = entry.binding ?: return false
        return entry.snapshot.details.sourceRevision != installedRevision(binding.sourceId)
    }

    /**
     * [entry] as the installed revision of its source reads it: the entry itself, without any query, unless
     * it is [outdated]; then its details and chapters are read again. Waits for the source.
     */
    fun renewed(entry: LibraryEntry): LibraryEntry {
        val binding = entry.binding ?: return entry
        if (!outdated(entry)) return entry
        loadDetails(entry.snapshot.details.manga.reference, true)
        return current(entry.libraryId, binding, entry.bindingRevision)
    }

    private fun current(
        libraryId: String,
        binding: MangaIdentity,
        expectedBindingRevision: Long,
    ): LibraryEntry {
        val refreshed = libraryEntryById(libraryId)
        if (refreshed.binding != binding ||
            refreshed.bindingRevision != expectedBindingRevision
        ) {
            throw SourceFailure("STALE_LIBRARY_BINDING")
        }
        return refreshed
    }

    /**
     * What opening [entry] refreshes, tested against its forecast, the cache policy and the
     * installation without calling the runner: nothing unless the work is due and its chapter list
     * outlived the details TTL; then the whole work when the installed revision changed or its status
     * is one the automatic updates skip (so the status is read again), else only its chapters.
     */
    fun chapterRefreshPart(entry: LibraryEntry): CatalogPart? {
        val sourceId = entry.binding?.sourceId ?: return null
        val revision =
            installations?.let { store ->
                val installation = store.installation(sourceId) ?: return null
                if (installation.status != InstallationStatus.READY || store.barrier(sourceId) != null) return null
                installation.revision
            }
        val automatic =
            checks?.let { store ->
                val today = LocalDate.ofInstant(Instant.ofEpochMilli(now()), zone)
                if (!ChapterIntervalBusinessService.eligible(store.schedule(entry.libraryId), today)) return null
                store.settings()
            }
        val obtainedAt = entry.snapshot.chaptersObtainedAt
        val ttlMillis = catalogCacheSettings().detailsTtlMinutes * 60_000
        if (obtainedAt != null && now() - obtainedAt < ttlMillis) return null
        if (entry.snapshot.details.sourceRevision != revision) return CatalogPart.ALL
        if (automatic?.skipsStatus(entry.snapshot.details.manga.status) == true) return CatalogPart.ALL
        return CatalogPart.CHAPTERS
    }

    fun libraryEntry(
        sourceId: String,
        mangaId: String,
    ): LibraryEntry = library.entry(MangaIdentity(sourceId, mangaId)) ?: throw SourceFailure("LIBRARY_NOT_FOUND")

    fun inLibrary(
        sourceId: String,
        mangaId: String,
    ): Boolean = library.entry(MangaIdentity(sourceId, mangaId)) != null

    fun libraryMembership(
        sourceId: String,
        mangaId: String,
    ): LibraryEntry? = library.entry(MangaIdentity(sourceId, mangaId))

    fun addToLibrary(
        sourceId: String,
        mangaId: String,
    ): LibraryEntry {
        val identity = MangaIdentity(sourceId, mangaId)
        library.entry(identity)?.let { return it }
        val reference = selectedManga(sourceId, mangaId)?.reference ?: throw SourceFailure("CATALOG_EXPIRED", true)
        val snapshot = loadDetails(reference, false)
        return library.add(snapshot).also { covers?.captureQuietly(it.libraryId) }
    }

    fun removeFromLibrary(
        sourceId: String,
        mangaId: String,
    ) {
        val identity = MangaIdentity(sourceId, mangaId)
        val entry = library.entry(identity)
        library.remove(identity)
        if (entry != null) covers?.remove(entry.libraryId)
    }

    fun libraryDetails(
        sourceId: String,
        mangaId: String,
        forceRefresh: Boolean = false,
        part: CatalogPart = CatalogPart.ALL,
    ): MangaDetails =
        loadDetails(
            libraryEntry(sourceId, mangaId)
                .snapshot.details.manga.reference,
            forceRefresh,
            part,
        ).details

    override fun selection(
        sourceId: String,
        mangaId: String,
        chapterIds: List<String>,
    ): MangaDetails {
        val identity = MangaIdentity(sourceId, mangaId)
        val cached = catalog.snapshot(context(sourceId), identity)
        val entry = library.entry(identity)?.let { if (cached == null) renewed(it) else it }
        val snapshot = cached ?: entry?.sourceSnapshot ?: throw QueueFailure("CATALOG_EXPIRED")
        val currentRevision = installedRevision(sourceId)
        return CatalogBusinessService.selectChapters(snapshot, currentRevision, chapterIds)?.shownBy(entry)
            ?: throw QueueFailure("CATALOG_EXPIRED")
    }

    override fun librarySelection(
        libraryId: String,
        expectedBindingRevision: Long,
        chapterIds: List<String>,
    ): MangaDetails {
        val saved = libraryEntryById(libraryId)
        if (saved.bindingRevision != expectedBindingRevision) throw QueueFailure("STALE_LIBRARY_BINDING")
        val binding = saved.binding ?: throw QueueFailure("LIBRARY_SOURCE_UNKNOWN")
        val entry = renewed(saved)
        val revision = installedRevision(binding.sourceId)
        return CatalogBusinessService.selectChapters(entry.sourceSnapshot, revision, chapterIds)?.shownBy(entry)
            ?: throw QueueFailure("CATALOG_EXPIRED")
    }

    /** These details with the name and description [entry] shows, so its downloads carry them. */
    private fun MangaDetails.shownBy(entry: LibraryEntry?): MangaDetails =
        if (entry == null) this else copy(manga = entry.snapshot.details.manga)

    /**
     * Prepares the installed source for reading and returns its revision: fails with
     * `SOURCE_NOT_INSTALLED`, `SOURCE_UNINSTALL_IN_PROGRESS` or `SOURCE_UNAVAILABLE` otherwise.
     */
    fun prepareReading(sourceId: String): String? {
        applyPreferences(sourceId)
        return installedRevision(sourceId)
    }

    /** Whether chapters of [sourceId] can be read online right now, without contacting the source. */
    fun readable(sourceId: String): Boolean = runCatching { installedRevision(sourceId) }.isSuccess

    /** The catalog details kept in memory for a work of an installed source, without loading them. */
    fun cachedDetails(
        sourceId: String,
        mangaId: String,
    ): CatalogSnapshot? =
        runCatching { catalog.snapshot(context(sourceId), MangaIdentity(sourceId, mangaId)) }
            .getOrNull()

    private fun installedRevision(sourceId: String): String? {
        if (installations == null) return null
        val installed = installations.installation(sourceId) ?: throw SourceFailure("SOURCE_NOT_INSTALLED")
        if (installations.barrier(sourceId)?.kind == SourceOperationKind.UNINSTALL) throw SourceFailure("SOURCE_UNINSTALL_IN_PROGRESS")
        if (installed.status != InstallationStatus.READY ||
            runtime.sources().none { it.id == sourceId && it.sourceRevision == installed.revision }
        ) {
            throw SourceFailure("SOURCE_UNAVAILABLE")
        }
        return installed.revision
    }

    private fun context(sourceId: String): CatalogContext =
        CatalogContext(
            sourceId,
            settings.preferences(sourceId),
            sessions(sourceId),
            installedRevision(sourceId),
        )

    private fun sessions(sourceId: String): List<SourceSession> = queue.sessions().filter { it.sourceId == sourceId }

    /**
     * The sessions of [sourceId] right after a catalog operation returned, which keys its result.
     * The runner opens a source's session on the source's first operation and announces it before
     * replying, but the queue tick mirrors it only later: mirroring it here keeps that first result
     * reachable from the next request's context instead of expiring it.
     */
    private fun settledSessions(sourceId: String): List<SourceSession> {
        val known = sessions(sourceId)
        val live =
            try {
                runtime.state().sessions.filter { it.sourceId == sourceId }
            } catch (_: SourceFailure) {
                return known
            }
        val changed = live.filter { it !in known }
        if (changed.isEmpty()) return known
        changed.forEach(queue::saveSession)
        return sessions(sourceId)
    }

    /**
     * Installed sources as recorded by the backend, without asking the runner: the descriptor and
     * revision come from the durable installation. Whether the runner has that revision loaded right
     * now is reported by the installation status, and execution is still checked by the runner.
     */
    fun language(sourceId: String): String? =
        installations
            ?.installation(sourceId)
            ?.source
            ?.descriptor
            ?.language

    fun sources(): List<SourceDescriptor> {
        val desired = desiredInstallations() ?: return runtime.sources()
        return desired.values
            .map { it.source.descriptor.copy(sourceRevision = it.revision) }
            .sortedBy { it.id }
    }

    private fun desiredInstallations() =
        installations
            ?.installations()
            ?.filter {
                it.status == InstallationStatus.READY && installations.barrier(it.sourceId)?.kind != SourceOperationKind.UNINSTALL
            }?.associateBy { it.sourceId }

    /** Installed sources whose revision the runner has loaded right now. */
    private fun loadedSources(): List<SourceDescriptor> {
        val desired = desiredInstallations() ?: return runtime.sources()
        if (desired.isEmpty()) return emptyList()
        return runtime.sources().filter { source ->
            val installed = desired[source.id]
            installed != null && installed.revision == source.sourceRevision
        }
    }

    internal fun unavailableSources(jobs: List<DownloadJob>): Set<String> {
        if (installations == null || jobs.isEmpty()) return emptySet()
        val loaded = loadedSources().associate { it.id to it.sourceRevision }
        return jobs
            .filter { !loaded.containsKey(it.sourceId) || (it.sourceRevision != null && loaded[it.sourceId] != it.sourceRevision) }
            .mapTo(mutableSetOf()) { it.sourceId }
    }

    fun invalidateSource(sourceId: String) = catalog.invalidateSource(sourceId)

    fun cancelDiscovery(operationId: String) = runtime.cancel(operationId)

    fun migrationDetails(reference: SourceReference): CatalogSnapshot {
        applyPreferences(reference.sourceId)
        return CatalogSnapshot(runtime.details(reference), now())
    }

    /** Opening the search starts a stopped runner in the background, before the first query. */
    fun prewarm() = leases.prewarm()

    fun search(
        sourceId: String,
        page: Int,
        query: String,
        filters: Map<String, Any?>,
        forceRefresh: Boolean = false,
        requestId: String? = null,
    ): MangaPage {
        require(page > 0)
        SearchQueries.requireQuery(query)
        requestId?.let(SearchQueries::requireRequestId)
        installedRevision(sourceId)
        val effective = runtime.filters(sourceId).associate { it.id to it.defaultValue } + filters
        val key = CatalogSearch(context(sourceId), query, page, effective)
        if (!forceRefresh) catalog.cachedSearch(key)?.let { return it }
        // Searches that must reach their source wait for a slot in order instead of failing for lack of room.
        return searches.holding(requestId) {
            catalog.search(key, forceRefresh, settledSessions = { settledSessions(sourceId) }) {
                applyPreferences(sourceId)
                if (requestId == null) {
                    runtime.search(sourceId, page, query, effective)
                } else {
                    runtime.search(sourceId, page, query, effective, requestId)
                }
            }
        }
    }

    /**
     * Cancels a catalog search: one still waiting for a slot leaves the queue without running, otherwise its runner
     * operation is cancelled; unknown or finished searches are ignored. A search waiting for a person already answered
     * `INTERVENTION_REQUIRED`: its operation stays, since cancelling it would end the verification the person is about
     * to solve.
     */
    fun cancelSearch(requestId: String) {
        SearchQueries.requireRequestId(requestId)
        if (searches.cancel(requestId)) return
        if (runCatching { runtime.work(requestId).state }.getOrNull() == SourceWorkState.WAITING) return
        runCatching { runtime.cancel(requestId) }
    }

    fun details(reference: SourceReference): MangaDetails = loadDetails(reference, false).details

    private fun loadDetails(
        reference: SourceReference,
        forceRefresh: Boolean,
        requestedPart: CatalogPart = CatalogPart.ALL,
        origin: DiscoveryOrigin = DiscoveryOrigin.MANUAL,
        runId: String? = null,
        discovered: (ChapterDiscovery) -> Unit = {},
    ): CatalogSnapshot {
        val identity = MangaIdentity(reference.sourceId, reference.id)
        val membership = library.entry(identity)
        val context = context(reference.sourceId)
        val kept =
            if (requestedPart == CatalogPart.ALL) {
                null
            } else {
                catalog.snapshot(context, identity) ?: membership?.sourceSnapshot
                    ?: throw SourceFailure("CATALOG_EXPIRED", true)
            }
        // A part never joins what another revision of the source read: both are read again.
        val previous = kept?.takeIf { it.details.sourceRevision == context.sourceRevision }
        val part = if (previous == null) CatalogPart.ALL else requestedPart
        var published = false
        val result =
            catalog.details(
                context,
                identity,
                forceRefresh,
                part = part,
                settledSessions = { settledSessions(reference.sourceId) },
                publish = { snapshot ->
                    if (membership != null) {
                        val refresh = library.refreshSnapshot(identity, membership.membershipRevision, snapshot, origin, runId)
                        published = refresh.published
                        refresh.discovery?.let(discovered)
                    }
                },
            ) {
                applyPreferences(reference.sourceId)
                val loaded =
                    if (previous == null) {
                        CatalogSnapshot(runtime.details(reference), now())
                    } else {
                        val updated = runtime.updateDetails(previous.details, part == CatalogPart.DETAILS, part == CatalogPart.CHAPTERS)
                        CatalogBusinessService.mergePartialRefresh(previous, updated, part, now())
                    }
                // An empty list never means that every chapter of a library work disappeared.
                if (membership != null && part != CatalogPart.DETAILS && loaded.details.chapters.isEmpty() &&
                    membership.snapshot.details.chapters
                        .isNotEmpty()
                ) {
                    throw SourceFailure("NO_CHAPTERS")
                }
                loaded
            }
        if (published && membership != null) covers?.captureIfChanged(membership.libraryId)
        return result
    }

    fun details(
        sourceId: String,
        mangaId: String,
        forceRefresh: Boolean = false,
        part: CatalogPart = CatalogPart.ALL,
    ): CatalogSnapshot =
        loadDetails(selectedManga(sourceId, mangaId)?.reference ?: throw SourceFailure("CATALOG_EXPIRED", true), forceRefresh, part)

    fun selectedManga(
        sourceId: String,
        mangaId: String,
    ): Manga? =
        catalog.manga(context(sourceId), MangaIdentity(sourceId, mangaId))
            ?: library
                .entry(MangaIdentity(sourceId, mangaId))
                ?.snapshot
                ?.details
                ?.manga

    fun cover(
        sourceId: String,
        mangaId: String,
    ): Pair<String, ByteArray> {
        val manga = selectedManga(sourceId, mangaId) ?: throw SourceFailure("MANGA_NOT_FOUND")
        return cover(manga)
    }

    fun cover(manga: Manga): Pair<String, ByteArray> {
        if (manga.coverUrl.isNullOrBlank()) throw SourceFailure("COVER_NOT_FOUND")
        return CoverImages.read(runtime.cover(manga.reference))
    }

    fun filters(sourceId: String): List<SourceFilter> {
        installedRevision(sourceId)
        return runtime.filters(sourceId)
    }

    fun preferences(sourceId: String): List<SourcePreference> {
        installedRevision(sourceId)
        return runtime.preferences(sourceId)
    }

    fun preferenceValues(sourceId: String): Map<String, Any?> = settings.preferences(sourceId)

    fun savePreferences(
        sourceId: String,
        values: Map<String, Any?>,
    ): Map<String, Any?> {
        installedRevision(sourceId)
        return runtime.savePreferences(sourceId, values).also {
            settings.savePreferences(sourceId, it)
            catalog.invalidateSource(sourceId)
        }
    }

    fun configure(
        sessionId: String,
        expectedGeneration: Long,
        identity: SourceIdentity,
    ): SourceSession = runtime.configure(sessionId, expectedGeneration, identity).also(queue::saveSession)

    fun refreshState(): RuntimeState =
        runtime.state().also { state ->
            queue.endSessions(state.sessions.map { it.id }.toSet())
            state.sessions.forEach(queue::saveSession)
            state.interventions.forEach(queue::saveIntervention)
            val current = state.interventions.map { it.id }.toSet()
            for (old in queue.interventions()) {
                if (old.id in current || old.state in Intervention.TERMINAL_STATES) continue
                val session = state.sessions.firstOrNull { it.id == old.sessionId }
                // Gone from the runner's state: without its session the generation that held it ended.
                val (status, endReason) =
                    when (session?.status) {
                        null -> "BROWSER_LOST" to "RUNNER_STOPPED"
                        "BROWSER_LOST" -> "BROWSER_LOST" to "BROWSER_LOST"
                        "ACTIVE" -> "RESOLVED" to "RESOLVED"
                        else -> "EXPIRED" to "EXPIRED"
                    }
                queue.saveIntervention(
                    old.copy(
                        state = status,
                        revision = old.revision + 1,
                        updatedAt = now(),
                        browserAvailable = false,
                        endReason = old.endReason ?: endReason,
                    ),
                )
            }
        }

    /**
     * The verifications of the running generation, none while the runner is stopped, or null while its
     * state is unavailable. Never starts the runner.
     */
    fun liveInterventions(): List<Intervention>? =
        try {
            runtime.state().interventions
        } catch (_: SourceFailure) {
            null
        }

    fun cancelIntervention(id: String) = runtime.cancelIntervention(id)

    fun retrySource(sourceId: String) {
        val state = refreshState()
        val sessions = state.sessions.filter { it.sourceId == sourceId }
        for (session in sessions.filter { it.status in setOf("EXPIRED", "CANCELLED", "BROWSER_LOST") }) {
            queue.saveSession(runtime.retrySession(session.id, session.generation))
        }
        // The running generation has not opened this source yet (e.g. after a restart): the
        // runner opens it, so a session restored as BROWSER_LOST is reset before work resumes.
        if (sessions.isEmpty()) {
            try {
                queue.saveSession(runtime.retrySource(sourceId))
            } catch (_: SourceFailure) {
                // Without a runner the work is still queued again; admission waits for the source.
            }
        }
    }

    private fun applyPreferences(sourceId: String) {
        installedRevision(sourceId)
        val saved = settings.preferences(sourceId)
        if (saved.isNotEmpty()) runtime.savePreferences(sourceId, saved)
    }
}
