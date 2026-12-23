package app.mangahappiness.application.services

import app.mangahappiness.application.MihonBackupCodec
import app.mangahappiness.application.MihonFailure
import app.mangahappiness.application.MihonSourceInstaller
import app.mangahappiness.application.SourceFailure
import app.mangahappiness.application.SourceRuntime
import app.mangahappiness.application.TrackerFailure
import app.mangahappiness.application.models.HistoryRecord
import app.mangahappiness.application.models.LocalWorkCandidate
import app.mangahappiness.application.models.MihonBackup
import app.mangahappiness.application.models.MihonCatalogWork
import app.mangahappiness.application.models.MihonImportView
import app.mangahappiness.application.models.MihonWork
import app.mangahappiness.application.models.TrackerCredentials
import app.mangahappiness.application.models.TrackerWork
import app.mangahappiness.application.models.UpstreamChapterInput
import app.mangahappiness.application.models.UpstreamWorkInput
import app.mangahappiness.application.stores.MihonImportStore
import app.mangahappiness.application.stores.PersonalLibraryStore
import app.mangahappiness.application.stores.ReadingProgressStore
import app.mangahappiness.application.stores.TrackerLinkStore
import app.mangahappiness.domain.models.catalog.Manga
import app.mangahappiness.domain.models.library.Category
import app.mangahappiness.domain.models.library.LibraryEntry
import app.mangahappiness.domain.models.library.WorkMetadataEdit
import app.mangahappiness.domain.models.mihon.MihonChapterHint
import app.mangahappiness.domain.models.mihon.MihonCredential
import app.mangahappiness.domain.models.mihon.MihonCredentialState
import app.mangahappiness.domain.models.mihon.MihonCustomization
import app.mangahappiness.domain.models.mihon.MihonImportKind
import app.mangahappiness.domain.models.mihon.MihonImportSession
import app.mangahappiness.domain.models.mihon.MihonImportState
import app.mangahappiness.domain.models.mihon.MihonImportWork
import app.mangahappiness.domain.models.mihon.MihonLinkState
import app.mangahappiness.domain.models.mihon.MihonPendingReason
import app.mangahappiness.domain.models.mihon.MihonSourceOffer
import app.mangahappiness.domain.models.mihon.MihonSourceResolution
import app.mangahappiness.domain.models.mihon.MihonSourceState
import app.mangahappiness.domain.models.mihon.MihonTarget
import app.mangahappiness.domain.models.mihon.MihonWorkChapter
import app.mangahappiness.domain.models.mihon.MihonWorkLink
import app.mangahappiness.domain.models.mihon.MihonWorkResult
import app.mangahappiness.domain.models.mihon.MihonWorkState
import app.mangahappiness.domain.models.source.SourceDescriptor
import app.mangahappiness.domain.models.source.SourceReference
import app.mangahappiness.domain.models.tracker.TrackerWorkKey
import app.mangahappiness.domain.services.MihonImportBusinessService
import app.mangahappiness.domain.services.ReadingProgressBusinessService
import app.mangahappiness.domain.services.WorkNsfwBusinessService
import app.mangahappiness.domain.services.WorkTitleBusinessService
import java.io.InputStream
import java.text.Normalizer
import java.util.UUID
import java.util.concurrent.CancellationException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.FutureTask

/**
 * Mihon backup imports. A personal session (every role) merges a backup into the caller's own
 * collection: works of the server catalog, personal categories, progress and tracker links. A
 * server session (curator or administrator, checked by the routes) admits works into the shared
 * catalog through the ordinary admission and ignores every personal field of the file.
 *
 * Each session belongs to the account and kind it was created with; any other account or kind gets
 * `MIHON_SESSION_NOT_FOUND`. Identities are converted by the source (`upstreamIdentity`) in a
 * background worker: `offline` sources in batches, `online` ones per work under a stable operation
 * ID, so a restart continues from the works not converted yet. Nothing changes the catalog or a
 * collection before the confirmation, and each work is applied and recorded on its own.
 */
class MihonImportService(
    private val store: MihonImportStore,
    private val codec: MihonBackupCodec,
    private val runtime: SourceRuntime,
    private val sources: SourceService,
    private val personal: PersonalLibraryStore,
    private val progress: ReadingProgressStore,
    private val links: TrackerLinkStore,
    private val trackers: TrackerService,
    private val installer: MihonSourceInstaller,
    private val history: ReadingHistoryService,
    private val maxFileBytes: Long = 256L * 1024 * 1024,
    private val expiryMillis: Long = 7L * 24 * 60 * 60 * 1000,
    private val now: () -> Long = System::currentTimeMillis,
    private val newId: () -> String = { UUID.randomUUID().toString() },
    private val worker: ExecutorService =
        Executors.newSingleThreadExecutor { Thread(it, "manga-mihon-import").apply { isDaemon = true } },
    private val failed: (sessionId: String, failure: Exception) -> Unit = { _, _ -> },
    private val coverUrl: (LibraryEntry) -> String? = { null },
    /** Applies the customized data of the works a server import admits. */
    private val metadata: WorkMetadataService? = null,
) : AutoCloseable {
    private val locks = ConcurrentHashMap<String, Any>()
    private val analyses = ConcurrentHashMap<String, FutureTask<Unit>>()

    /** The caller's newest session of this kind, in the step where it stopped. */
    fun current(
        owner: String,
        kind: MihonImportKind,
    ): MihonImportView? {
        purgeExpired()
        return store.latest(owner, kind)?.let(::view)
    }

    fun session(
        owner: String,
        kind: MihonImportKind,
        id: String,
    ): MihonImportView = view(owned(owner, kind, id))

    /**
     * Reads [input] and starts a session in the conversion step. A previous reported session of the
     * caller and kind is discarded; an open one fails with `MIHON_SESSION_ACTIVE`. Personal sessions
     * keep the personal data of each work and the supported tracker credentials of the file,
     * encrypted; server sessions keep neither.
     */
    fun start(
        owner: String,
        kind: MihonImportKind,
        input: InputStream,
    ): MihonImportView {
        val backup = codec.read(input, maxFileBytes)
        return locked("owner:$owner:${kind.name}") {
            purgeExpired()
            store.latest(owner, kind)?.let { latest ->
                if (latest.state.open) throw MihonFailure(MihonFailure.SESSION_ACTIVE)
                store.delete(latest.id)
            }
            val time = now()
            val names = backup.sources.associate { it.sourceId to it.name }
            // Backups may also contain reading history outside the library. Keep retired entries
            // only when the backup ties them to a favorite so their progress can be carried over.
            val groups = groupMihonBackup(backup.works).filter { members -> members.any { it.favorite } }
            val groupedWorks = groups.flatMapIndexed { group, members -> members.map { group to it } }
            val session =
                MihonImportSession(
                    id = newId(),
                    owner = owner,
                    kind = kind,
                    state = MihonImportState.CONVERTING,
                    createdAt = time,
                    updatedAt = time,
                    expiresAt = time + expiryMillis,
                    ignored = ignored(backup, kind),
                    sources =
                        groupedWorks
                            .map { (_, work) -> work.source }
                            .filter { it != MIHON_MERGED_SOURCE }
                            .distinct()
                            .map { MihonSourceResolution(it.toString(), names[it].orEmpty(), MihonSourceState.MISSING) },
                )
            val categories = backup.categories.associate { it.order to it.name }
            val works =
                groupedWorks.mapIndexed { index, (group, work) ->
                    val history = work.history.groupingBy { it.url }.fold(0L) { latest, record -> maxOf(latest, record.lastRead) }
                    MihonImportWork(
                        key = index,
                        upstreamSource = work.source.toString(),
                        upstreamUrl = work.url,
                        title = work.title,
                        state = MihonWorkState.PENDING,
                        reason = MihonPendingReason.NOT_RECOGNIZED.takeIf { work.source == MIHON_MERGED_SOURCE },
                        group = group,
                        categories =
                            if (kind ==
                                MihonImportKind.PERSONAL
                            ) {
                                work.categories.mapNotNull(categories::get).distinct()
                            } else {
                                emptyList()
                            },
                        chapters =
                            if (kind == MihonImportKind.PERSONAL) {
                                work.chapters.map {
                                    MihonWorkChapter(
                                        it.url,
                                        it.name,
                                        it.chapterNumber,
                                        it.read,
                                        it.lastPageRead,
                                        lastRead = history[it.url],
                                    )
                                }
                            } else {
                                emptyList()
                            },
                        links =
                            if (kind == MihonImportKind.PERSONAL) {
                                work.tracking.mapNotNull { track ->
                                    PROVIDERS[track.syncId]?.let {
                                        MihonWorkLink(it, track.mediaId.toString(), track.trackingUrl.ifBlank { null }, track.title)
                                    }
                                }
                            } else {
                                emptyList()
                            },
                        customization = if (kind == MihonImportKind.SERVER) customization(work) else null,
                    )
                }
            val credentials =
                if (kind == MihonImportKind.PERSONAL) {
                    backup.trackerTokens.bySyncId
                        .mapNotNull { (syncId, value) -> PROVIDERS[syncId]?.let { it to value } }
                        .toMap()
                } else {
                    emptyMap()
                }
            store.create(session, works, credentials)
            scheduleAnalysis(session)
            view(session)
        }
    }

    /** Continues the sessions a restart interrupted while converting or applying. */
    fun recover() {
        purgeExpired()
        for (session in store.open()) {
            when (session.state) {
                MihonImportState.CONVERTING -> scheduleAnalysis(session)
                MihonImportState.APPLYING -> scheduleApplication(session)
                else -> Unit
            }
        }
    }

    /** Discards the caller's session with its works and credentials. */
    fun discard(
        owner: String,
        kind: MihonImportKind,
        id: String,
        analysisOnly: Boolean = false,
    ) = locked(id) {
        val session = owned(owner, kind, id)
        if (session.state == MihonImportState.APPLYING || (analysisOnly && session.state == MihonImportState.REPORTED)) {
            throw MihonFailure(MihonFailure.INVALID_STATE)
        }
        delete(session.id)
    }

    /** Searches the server library, optionally within one source, without calling the source. */
    fun catalog(
        query: String,
        sourceId: String? = null,
    ): List<MihonCatalogWork> {
        val text = foldedLibraryTitle(query.trim())
        if (text.isEmpty()) return emptyList()
        return sources
            .library()
            .asSequence()
            .filter { sourceId == null || it.binding?.sourceId == sourceId }
            .filter { entry ->
                foldedLibraryTitle(entry.snapshot.details.manga.title).contains(text) ||
                    entry.metadata.alternativeTitles.any { foldedLibraryTitle(it).contains(text) }
            }.take(MAX_RESULTS)
            .map {
                MihonCatalogWork(
                    it.libraryId,
                    it.identity.sourceId,
                    it.identity.mangaId,
                    it.snapshot.details.manga.title,
                    WorkNsfwBusinessService.effective(it),
                    coverUrl(it),
                    safeLink(it.snapshot.details.manga.reference.url),
                )
            }.toList()
    }

    /**
     * Chooses the destination of a work in review. A personal session accepts only a server catalog
     * work ([libraryId]); a server session also accepts a work of an installed source the caller
     * just found through search ([sourceId], [mangaId]).
     */
    fun choose(
        owner: String,
        kind: MihonImportKind,
        id: String,
        key: Int,
        libraryId: String?,
        sourceId: String?,
        mangaId: String?,
    ): MihonImportView =
        locked(id) {
            val session = reviewing(owner, kind, id)
            val work = store.work(session.id, key) ?: throw MihonFailure(MihonFailure.WORK_NOT_FOUND)
            val target =
                when {
                    libraryId != null -> {
                        val entry = sources.libraryMembershipById(libraryId) ?: throw MihonFailure(MihonFailure.TARGET_NOT_FOUND)
                        target(entry)
                    }

                    kind == MihonImportKind.SERVER && sourceId != null && mangaId != null -> {
                        sources.libraryMembership(sourceId, mangaId)?.let(::target)
                            ?: sources.selectedManga(sourceId, mangaId)?.let(::target)
                            ?: throw MihonFailure(MihonFailure.TARGET_NOT_FOUND)
                    }

                    else -> {
                        throw MihonFailure(MihonFailure.TARGET_NOT_FOUND)
                    }
                }
            val chapters = if (work.target?.sameWork(target) == true) work.chapters else work.chapters.map { it.copy(chapterId = null) }
            store.saveWorks(
                session.id,
                listOf(work.copy(state = MihonWorkState.MATCHED, reason = null, target = target, manual = true, chapters = chapters)),
            )
            view(touch(session))
        }

    /** Leaves a work out of the import ([skipped]) or brings it back to review. */
    fun skip(
        owner: String,
        kind: MihonImportKind,
        id: String,
        key: Int,
        skipped: Boolean,
    ): MihonImportView =
        locked(id) {
            val session = reviewing(owner, kind, id)
            val work = store.work(session.id, key) ?: throw MihonFailure(MihonFailure.WORK_NOT_FOUND)
            val next =
                when {
                    skipped -> work.copy(state = MihonWorkState.SKIPPED)
                    work.target != null -> work.copy(state = MihonWorkState.MATCHED)
                    else -> work.copy(state = MihonWorkState.PENDING, reason = work.reason ?: MihonPendingReason.NOT_RECOGNIZED)
                }
            store.saveWorks(session.id, listOf(next))
            view(touch(session))
        }

    /** Leaves out (or keeps) one tracker link of a work in a personal review. */
    fun skipLink(
        owner: String,
        id: String,
        key: Int,
        provider: String,
        skipped: Boolean,
    ): MihonImportView =
        locked(id) {
            val session = owned(owner, MihonImportKind.PERSONAL, id)
            if (session.state != MihonImportState.REVIEW) throw MihonFailure(MihonFailure.INVALID_STATE)
            val work = store.work(session.id, key) ?: throw MihonFailure(MihonFailure.WORK_NOT_FOUND)
            val state = if (skipped) MihonLinkState.SKIPPED else MihonLinkState.PENDING
            store.saveWorks(
                session.id,
                listOf(
                    work.copy(
                        links =
                            work.links.map {
                                if (it.provider ==
                                    provider
                                ) {
                                    it.copy(state = state)
                                } else {
                                    it
                                }
                            },
                    ),
                ),
            )
            view(touch(session))
        }

    /**
     * Installs, in a server session, the offer the session suggested for an upstream source. Any
     * offer the session did not suggest fails with `MIHON_OFFER_NOT_IN_SESSION`. The conversion of
     * the works of that source runs again once the installation is ready ([resolveAgain]).
     */
    fun install(
        owner: String,
        id: String,
        offerId: String,
    ): String =
        locked(id) {
            val session = reviewing(owner, MihonImportKind.SERVER, id)
            val offer =
                session.sources.flatMap { it.offers }.firstOrNull { it.offerId == offerId }
                    ?: throw MihonFailure(MihonFailure.OFFER_NOT_IN_SESSION)
            installer.install(offer.offerId, offer.catalogRevision, "mihon-${session.id}-${offer.sourceId}")
        }

    /** Reanalyzes pending works, including after a source installation. */
    fun resolveAgain(
        owner: String,
        kind: MihonImportKind,
        id: String,
    ): MihonImportView =
        locked(id) {
            val session = reviewing(owner, kind, id)
            val upstreamIds = session.sources.mapTo(mutableSetOf()) { it.upstreamId }
            val retry =
                store.works(session.id).filter {
                    it.state == MihonWorkState.PENDING && !it.manual && it.upstreamSource in upstreamIds
                }
            store.saveWorks(session.id, retry.map { it.copy(reason = null) })
            val next = save(session.copy(state = MihonImportState.CONVERTING))
            scheduleAnalysis(next)
            view(next)
        }

    /** Asks the provider which account a credential of the file belongs to, keeping the secret unseen. */
    fun validateCredential(
        owner: String,
        id: String,
        provider: String,
    ): MihonImportView =
        locked(id) {
            val session = owned(owner, MihonImportKind.PERSONAL, id)
            val credential = credential(session, provider)
            store.saveCredential(session.id, checked(owner, session, credential))
            view(session)
        }

    /**
     * Saves a validated credential of the file as the caller's connection. A connection to another
     * account of that provider is kept and the credential stays `DIVERGENT`; a refused one `REJECTED`.
     */
    fun acceptCredential(
        owner: String,
        id: String,
        provider: String,
    ): MihonImportView =
        locked(id) {
            val session = owned(owner, MihonImportKind.PERSONAL, id)
            val credential = credential(session, provider)
            val secret = store.credential(session.id, provider) ?: throw MihonFailure(MihonFailure.CREDENTIAL_NOT_FOUND)
            val next =
                try {
                    val (account, usable) = trackers.identifyImported(provider, secret)
                    if (trackers.adoptImported(owner, provider, account, usable) == null) {
                        credential.copy(state = MihonCredentialState.DIVERGENT, accountId = account.id, accountName = account.name)
                    } else {
                        credential.copy(state = MihonCredentialState.ACCEPTED, accountId = account.id, accountName = account.name)
                    }
                } catch (_: TrackerFailure) {
                    credential.copy(state = MihonCredentialState.REJECTED)
                }
            store.saveCredential(session.id, next)
            if (session.state == MihonImportState.REPORTED) linkPending(owner, session)
            view(session)
        }

    /**
     * Creates, after the report, the links left pending for want of a connection, once the caller
     * connected the provider (by a recovered credential or the ordinary authentication).
     */
    fun applyPendingLinks(
        owner: String,
        id: String,
    ): MihonImportView =
        locked(id) {
            val session = owned(owner, MihonImportKind.PERSONAL, id)
            if (session.state != MihonImportState.REPORTED) throw MihonFailure(MihonFailure.INVALID_STATE)
            linkPending(owner, session)
            view(session)
        }

    /**
     * Confirms the review: every work not skipped must have a destination, else
     * `MIHON_UNRESOLVED_WORKS`. The works are applied in the background and the session ends in the
     * report; personal credentials not accepted are deleted.
     */
    fun confirm(
        owner: String,
        kind: MihonImportKind,
        id: String,
    ): MihonImportView =
        locked(id) {
            val session = reviewing(owner, kind, id)
            if (store.works(session.id).any { it.state == MihonWorkState.PENDING }) throw MihonFailure(MihonFailure.UNRESOLVED_WORKS)
            consolidate(session.id)
            val next = save(session.copy(state = MihonImportState.APPLYING))
            scheduleApplication(next)
            view(next)
        }

    override fun close() {
        worker.shutdownNow()
    }

    private fun scheduleAnalysis(session: MihonImportSession) {
        val id = session.id
        locked(id) {
            if (analyses.containsKey(id) || store.session(id)?.state != MihonImportState.CONVERTING) return@locked
            val task =
                object : FutureTask<Unit>({ run(id) { convert(session) } }, Unit) {
                    override fun done() {
                        analyses.remove(id, this)
                    }
                }
            analyses[id] = task
            try {
                worker.execute(task)
            } catch (failure: RuntimeException) {
                analyses.remove(id, task)
                throw failure
            }
        }
    }

    private fun scheduleApplication(session: MihonImportSession) {
        worker.execute {
            run(session.id) {
                val current = store.session(session.id)
                if (current?.state == MihonImportState.APPLYING) apply(current)
            }
        }
    }

    private fun run(
        id: String,
        work: () -> Unit,
    ) {
        try {
            work()
        } catch (_: CancellationException) {
            // The session was discarded, or the executor is shutting down.
        } catch (failure: Exception) {
            if (!Thread.currentThread().isInterrupted && store.session(id) != null) failed(id, failure)
        }
    }

    /** Resolves every upstream source of the session and converts the works not converted yet. */
    private fun convert(initial: MihonImportSession) {
        checkAnalysisActive(initial.id)
        val installed = sources.sources()
        val offers =
            if (initial.kind ==
                MihonImportKind.SERVER
            ) {
                runCatching { installer.offers() }.getOrDefault(emptyList())
            } else {
                emptyList()
            }
        val resolutions =
            initial.sources.map { source ->
                checkAnalysisActive(initial.id)
                // A source answers for its primary ID and for every ID it accepts.
                val candidates = installed.filter { source.upstreamId in it.upstreamSourceIds }
                val sourceOffers =
                    offers
                        .filter { source.upstreamId in it.source.descriptor.upstreamSourceIds && it.source.compatible }
                        .filter { offer -> installed.none { it.id == offer.source.descriptor.id } }
                        .map {
                            MihonSourceOffer(
                                it.id,
                                it.catalogRevision,
                                it.repositoryId,
                                it.source.descriptor.id,
                                it.source.descriptor.name,
                                it.source.descriptor.version,
                            )
                        }
                when (candidates.size) {
                    0 -> {
                        source.copy(state = MihonSourceState.MISSING, sourceId = null, candidates = emptyList(), offers = sourceOffers)
                    }

                    1 -> {
                        source.copy(
                            state = MihonSourceState.MATCHED,
                            sourceId = candidates.single().id,
                            candidates = listOf(candidates.single().id),
                            offers = emptyList(),
                        )
                    }

                    else -> {
                        source.copy(
                            state = MihonSourceState.AMBIGUOUS,
                            sourceId = null,
                            candidates = candidates.map { it.id },
                            offers = emptyList(),
                        )
                    }
                }
            }
        val session =
            locked(initial.id) {
                checkAnalysisActive(initial.id)
                save(reload(initial).copy(sources = resolutions))
            }
        val descriptors = installed.associateBy { it.id }
        for (resolution in resolutions) {
            checkAnalysisActive(session.id)
            val pending =
                store.works(session.id).filter {
                    it.upstreamSource == resolution.upstreamId && it.state == MihonWorkState.PENDING && it.reason == null && !it.manual
                }
            if (pending.isEmpty()) continue
            val descriptor = resolution.sourceId?.let(descriptors::get)
            val reason =
                when {
                    resolution.state == MihonSourceState.MISSING -> MihonPendingReason.NO_SOURCE
                    resolution.state == MihonSourceState.AMBIGUOUS -> MihonPendingReason.AMBIGUOUS_SOURCE
                    descriptor?.upstreamIdentity !in SourceDescriptor.UPSTREAM_IDENTITY_MODES -> MihonPendingReason.NO_CONVERSION
                    else -> null
                }
            if (reason != null || descriptor == null) {
                recordAnalysis(session.id, pending.map { it.copy(reason = reason ?: MihonPendingReason.NO_CONVERSION) })
                continue
            }
            val mode = checkNotNull(descriptor.upstreamIdentity)
            val batches = if (mode == "online") pending.map { listOf(it) } else pending.chunked(BATCH)
            for (batch in batches) {
                checkAnalysisActive(session.id)
                val operationId =
                    if (mode ==
                        "online"
                    ) {
                        "mihon-${session.id}-${batch.single().key}"
                    } else {
                        "mihon-${session.id}-${descriptor.id}-${batch.first().key}"
                    }
                val converted =
                    try {
                        runtime
                            .toLocal(
                                descriptor.id,
                                mode,
                                batch.map { work ->
                                    UpstreamWorkInput(
                                        work.key.toString(),
                                        work.upstreamUrl,
                                        work.title,
                                        work.chapters.filter { it.belongsToUpstreamWork }.map {
                                            UpstreamChapterInput(it.url, it.name, number(it.backupNumber))
                                        },
                                    )
                                },
                                operationId,
                                resolution.upstreamId,
                            ).associateBy { it.key }
                    } catch (_: SourceFailure) {
                        recordAnalysis(session.id, batch.map { it.copy(reason = MihonPendingReason.CONVERSION_FAILED) })
                        continue
                    }
                recordAnalysis(
                    session.id,
                    batch.map {
                        checkAnalysisActive(session.id)
                        matched(session, descriptor.id, it, converted[it.key.toString()])
                    },
                )
            }
        }
        checkAnalysisActive(session.id)
        matchExactTitles(session, installed)
        locked(session.id) {
            checkAnalysisActive(session.id)
            val current = reload(session)
            if (current.state == MihonImportState.CONVERTING) {
                consolidate(session.id)
                val upstreamIds = store.works(session.id).mapTo(mutableSetOf()) { it.upstreamSource }
                save(current.copy(state = MihonImportState.REVIEW, sources = current.sources.filter { it.upstreamId in upstreamIds }))
                analyses.remove(session.id)
            }
        }
    }

    /** Tries each unresolved title within its source, leaving destination changes in the ordinary review. */
    private fun matchExactTitles(
        session: MihonImportSession,
        installed: List<SourceDescriptor>,
    ) {
        val sourcesByName = installed.groupBy { it.name.trim() }
        val localIds =
            session.sources
                .mapNotNull { resolution ->
                    val sourceId =
                        when (resolution.state) {
                            MihonSourceState.MATCHED -> {
                                resolution.sourceId
                            }

                            MihonSourceState.MISSING -> {
                                sourcesByName[resolution.name.trim()]?.singleOrNull()?.id
                            }

                            MihonSourceState.AMBIGUOUS -> {
                                // In a personal review the name can narrow an ambiguous ID to one
                                // source for a catalog lookup, without running identity conversion.
                                if (session.kind == MihonImportKind.PERSONAL) {
                                    sourcesByName[resolution.name.trim()]
                                        ?.singleOrNull { it.id in resolution.candidates }
                                        ?.id
                                } else {
                                    null
                                }
                            }
                        }
                    sourceId?.let { resolution.upstreamId to it }
                }.toMap()
        val unresolved =
            store
                .works(session.id)
                .filter { it.state == MihonWorkState.PENDING && !it.manual && it.title.isNotBlank() }
                .mapNotNull { work -> localIds[work.upstreamSource]?.let { sourceId -> (sourceId to titleKey(work.title)) to work } }
                .groupBy({ it.first }, { it.second })
        if (unresolved.isEmpty()) return

        val boundLibrary = sources.library().filter { it.binding != null }
        val librarySourceIds = boundLibrary.mapTo(mutableSetOf()) { it.canonicalSourceId }
        val libraryTitles = boundLibrary.groupBy { it.canonicalSourceId to titleKey(it.snapshot.details.manga.title) }
        val alternativeTitles =
            boundLibrary
                .flatMap { entry -> entry.metadata.alternativeTitles.map { (entry.canonicalSourceId to titleKey(it)) to entry } }
                .groupBy({ it.first }, { it.second })
                .mapValues { (_, works) -> works.distinctBy { it.libraryId } }
        val failedSearches = mutableSetOf<String>()
        val personalReview = session.kind == MihonImportKind.PERSONAL
        for ((key, works) in unresolved) {
            checkAnalysisActive(session.id)
            val (sourceId, title) = key
            // A shown name comes before an alternative one, which counts only when a single work has it.
            val existing = libraryTitles[key] ?: alternativeTitles[key]?.takeIf { it.size == 1 }.orEmpty()
            val destination =
                when {
                    existing.isNotEmpty() -> {
                        existing.singleOrNull()?.let(::target)
                    }

                    personalReview && (sourceId !in librarySourceIds || sourceId in failedSearches) -> {
                        null
                    }

                    else -> {
                        try {
                            searchExactTitle(sourceId, title, catalogOnly = personalReview)
                        } catch (failure: SourceFailure) {
                            if (failure.code != "INVALID_ARGUMENT") failedSearches += sourceId
                            null
                        }
                    }
                } ?: continue
            recordAnalysis(
                session.id,
                works.map { work ->
                    work.copy(
                        state = MihonWorkState.MATCHED,
                        reason = null,
                        target = destination,
                        chapters = work.chapters.map { it.copy(chapterId = null, sourceNumber = null) },
                    )
                },
            )
        }
    }

    private fun searchExactTitle(
        sourceId: String,
        title: String,
        catalogOnly: Boolean,
    ): MihonTarget? {
        val found =
            sources
                .search(sourceId, 1, title, emptyMap())
                .items
                .filter { it.reference.sourceId == sourceId && titleKey(it.title) == title }
                .distinctBy { it.reference.id }
                .singleOrNull()
        // Personal imports cannot admit works. For server imports, admission checks the
        // search reference's details only after confirmation.
        return found?.let { manga ->
            sources.libraryMembership(sourceId, manga.reference.id)?.let(::target) ?: manga.takeUnless { catalogOnly }?.let(::target)
        }
    }

    private fun consolidate(sessionId: String) {
        val works = store.works(sessionId)
        for (entries in works.filter { it.group != null }.groupBy { it.group }.values) {
            if (entries.size == 1) continue
            val available = entries.filter { it.target != null }
            val inLibrary = available.filter { it.target?.libraryId != null }
            val candidates = inLibrary.ifEmpty { available }
            val chosen =
                candidates.firstOrNull()?.takeIf { first ->
                    candidates.all { checkNotNull(it.target).sameWork(checkNotNull(first.target)) }
                }
            merge(sessionId, chosen ?: entries.first(), entries, chosen?.target)
        }
        val matched = store.works(sessionId).filter { it.state == MihonWorkState.MATCHED }
        for (entries in matched.groupBy { checkNotNull(it.target).let { target -> target.sourceId to target.mangaId } }.values) {
            val first = entries.first()
            if (entries.size > 1) merge(sessionId, first, entries, first.target)
        }
    }

    private fun merge(
        sessionId: String,
        primary: MihonImportWork,
        entries: List<MihonImportWork>,
        target: MihonTarget?,
    ) {
        val ordered = listOf(primary) + entries.filter { it.key != primary.key }
        val merged =
            primary.copy(
                group = null,
                state = if (target != null) MihonWorkState.MATCHED else MihonWorkState.PENDING,
                reason = if (target != null) null else primary.reason ?: MihonPendingReason.NOT_RECOGNIZED,
                target = target,
                categories = ordered.flatMap { it.categories }.distinct(),
                chapters =
                    ordered
                        .flatMap { work ->
                            val sameUpstream = work.upstreamSource == primary.upstreamSource && work.upstreamUrl == primary.upstreamUrl
                            val sameTarget = target != null && work.target?.sameWork(target) == true
                            work.chapters.map { chapter ->
                                chapter.copy(
                                    chapterId = chapter.chapterId.takeIf { sameTarget },
                                    belongsToUpstreamWork = sameUpstream && chapter.belongsToUpstreamWork,
                                )
                            }
                        }.distinct(),
                links = ordered.flatMap { it.links }.distinctBy { it.provider },
                customization =
                    MihonCustomization(
                        ordered.firstNotNullOfOrNull { it.customization?.title },
                        ordered.firstNotNullOfOrNull { it.customization?.description },
                        WorkTitleBusinessService.informed(ordered.flatMap { it.customization?.alternativeTitles.orEmpty() }),
                    ).takeUnless { it.empty },
            )
        store.mergeWorks(sessionId, merged, ordered.drop(1).map { it.key })
    }

    private fun MihonTarget.sameWork(other: MihonTarget): Boolean =
        if (libraryId != null &&
            other.libraryId != null
        ) {
            libraryId == other.libraryId
        } else {
            sourceId == other.sourceId && mangaId == other.mangaId
        }

    /** The work after conversion: matched to its destination, or pending with the reason. */
    private fun matched(
        session: MihonImportSession,
        sourceId: String,
        work: MihonImportWork,
        candidate: LocalWorkCandidate?,
    ): MihonImportWork {
        val mangaId = candidate?.mangaId ?: return work.copy(reason = MihonPendingReason.NOT_RECOGNIZED)
        var convertedIndex = 0
        val chapters =
            work.chapters.map { chapter ->
                if (!chapter.belongsToUpstreamWork) return@map chapter
                val converted =
                    candidate.chapters.getOrNull(convertedIndex++)?.takeIf { it.url == chapter.url }
                        ?: candidate.chapters.firstOrNull { it.url == chapter.url }
                chapter.copy(chapterId = converted?.chapterId, sourceNumber = converted?.number)
            }
        val entry = sources.libraryMembership(sourceId, mangaId)
        val target =
            when {
                entry != null -> {
                    target(entry)
                }

                session.kind == MihonImportKind.PERSONAL -> {
                    null
                }

                candidate.reference != null -> {
                    checkAnalysisActive(session.id)
                    confirmed(candidate.reference)
                }

                else -> {
                    null
                }
            }
        if (target == null) {
            val reason = if (session.kind == MihonImportKind.PERSONAL) MihonPendingReason.NOT_IN_CATALOG else MihonPendingReason.NOT_FOUND
            return work.copy(reason = reason, chapters = chapters)
        }
        return work.copy(state = MihonWorkState.MATCHED, reason = null, target = target, chapters = chapters)
    }

    /**
     * A converted work is only a candidate: the server import uses it after the source finds it
     * through its details, and leaves it pending (`NOT_FOUND`) otherwise.
     */
    private fun confirmed(reference: SourceReference): MihonTarget? =
        try {
            val details = sources.details(reference)
            MihonTarget(reference.sourceId, reference.id, null, details.manga.title, details.manga.reference.json)
        } catch (_: SourceFailure) {
            null
        }

    /** Applies the works marked in the review, one at a time, and ends the session in the report. */
    private fun apply(session: MihonImportSession) {
        val categories =
            if (session.kind ==
                MihonImportKind.PERSONAL
            ) {
                personal.categories(session.owner).toMutableList()
            } else {
                mutableListOf()
            }
        for (work in store.works(session.id).filter { it.state == MihonWorkState.MATCHED }) {
            val result =
                try {
                    if (session.kind == MihonImportKind.PERSONAL) applyPersonal(session.owner, work, categories) else applyServer(work)
                } catch (failure: SourceFailure) {
                    work.copy(
                        state = MihonWorkState.FAILED,
                        reason = MihonPendingReason.NOT_FOUND,
                        result = MihonWorkResult(error = failure.code),
                    )
                } catch (failure: RuntimeException) {
                    work.copy(state = MihonWorkState.FAILED, result = MihonWorkResult(error = failure.javaClass.simpleName))
                }
            locked(session.id) { if (store.session(session.id) != null) store.saveWorks(session.id, listOf(result)) }
        }
        locked(session.id) {
            val current = reload(session)
            store.deleteCredentials(current.id)
            // The works already in the library keep their names: what the file had for them is reported.
            val kept =
                store.works(session.id).count {
                    it.customization != null && it.state == MihonWorkState.APPLIED && it.result?.admitted != true
                }
            val ignored = if (kept == 0) current.ignored else current.ignored + (MihonBackup.WORK_NAMES to kept)
            save(current.copy(state = MihonImportState.REPORTED, ignored = ignored))
        }
    }

    /** Admits a new work through the ordinary admission (which applies each account's automatic inclusion). */
    private fun applyServer(work: MihonImportWork): MihonImportWork {
        val target = checkNotNull(work.target)
        if (target.libraryId != null || sources.inLibrary(target.sourceId, target.mangaId)) {
            return work.copy(state = MihonWorkState.APPLIED, result = MihonWorkResult())
        }
        val reference = target.reference ?: throw SourceFailure("MANGA_NOT_FOUND")
        sources.details(SourceReference(target.sourceId, target.mangaId, reference))
        val entry = sources.addToLibrary(target.sourceId, target.mangaId)
        work.customization?.let { customize(entry, it) }
        return work.copy(
            state = MihonWorkState.APPLIED,
            target = target.copy(libraryId = entry.libraryId),
            result = MihonWorkResult(admitted = true),
        )
    }

    /** Gives a work just admitted the names and the description of the file, as a curator would. */
    private fun customize(
        entry: LibraryEntry,
        value: MihonCustomization,
    ) {
        metadata?.edit(
            entry.libraryId,
            entry.metadata.revision,
            WorkMetadataEdit(
                value.title?.takeIf { it != entry.metadata.sourceTitle },
                value.description?.takeIf { it != entry.metadata.sourceDescription.orEmpty() },
                entry.metadata.alternativeTitles + value.alternativeTitles,
            ),
        )
    }

    /** The customized data of [work] within the limits of the library, or null without any. */
    private fun customization(work: MihonWork): MihonCustomization? =
        MihonCustomization(
            work.customTitle?.trim()?.takeIf { it.length <= WorkTitleBusinessService.MAX_TITLE },
            work.customDescription?.take(WorkTitleBusinessService.MAX_DESCRIPTION),
            WorkTitleBusinessService.informed(work.alternativeTitles),
        ).takeUnless { it.empty }

    /** Adds the work to the caller's collection and merges its categories, progress and links. */
    private fun applyPersonal(
        owner: String,
        work: MihonImportWork,
        categories: MutableList<Category>,
    ): MihonImportWork {
        val target = checkNotNull(work.target)
        val libraryId = checkNotNull(target.libraryId)
        val entry = sources.libraryMembershipById(libraryId) ?: throw SourceFailure("LIBRARY_NOT_FOUND")
        personal.add(owner, setOf(libraryId))
        var added = 0
        val chosen =
            work.categories.mapNotNull { name ->
                MihonImportBusinessService.category(categories, name)
                    ?: runCatching { personal.createCategory(owner, Category.name(name)) }.getOrNull()?.also {
                        categories += it
                        added++
                    }
            }
        if (chosen.isNotEmpty()) {
            val current = personal.memberships(owner)[libraryId].orEmpty()
            personal.assign(owner, libraryId, current + chosen.map { it.id })
        }
        val sameSource = entry.binding?.sourceId == target.sourceId
        val listed = entry.chapters.map { it.chapter }
        val hints =
            work.chapters.map {
                MihonChapterHint(
                    it.chapterId.takeIf { sameSource },
                    MihonImportBusinessService.number(it.sourceNumber, it.backupNumber, it.name),
                )
            }
        val matches = MihonImportBusinessService.matchChapters(listed, hints)
        matches
            .mapNotNull { (index, chapter) ->
                work.chapters[index].lastRead?.takeIf { it > 0 }?.let {
                    HistoryRecord(libraryId, ReadingProgressBusinessService.identity(chapter), chapter.name, chapter.number, it)
                }
            }.maxByOrNull(HistoryRecord::readAt)
            ?.let { history.merge(owner, it) }
        var applied = 0
        val byChapter = matches.entries.groupBy({ it.value }, { work.chapters[it.key] })
        for ((chapter, backups) in byChapter) {
            val read = backups.any { it.read }
            val lastPage = backups.maxOf { it.lastPageRead }
            val identity = ReadingProgressBusinessService.identity(chapter)
            repeat(2) {
                val current = progress.chapter(owner, identity)
                val change = MihonImportBusinessService.progressChange(current, read, lastPage) ?: return@repeat
                val saved = progress.save(owner, identity, change, current?.revision ?: 0)
                if (!saved.conflict) {
                    if (saved.changed) applied++
                    return@repeat
                }
            }
        }
        val connections = trackers.connections(owner)
        val key = TrackerWorkKey.Library(libraryId)
        val existing = links.links(owner, key)
        val nextLinks =
            work.links.map { link ->
                if (link.state != MihonLinkState.PENDING) return@map link
                val connection = connections.firstOrNull { it.provider == link.provider } ?: return@map link
                if (existing.any { it.connectionId == connection.id }) {
                    link.copy(state = MihonLinkState.KEPT_EXISTING)
                } else {
                    links.save(
                        owner,
                        connection.id,
                        key,
                        TrackerWork(link.remoteId, link.remoteTitle.ifBlank { link.remoteId }, url = link.remoteUrl),
                    )
                    link.copy(state = MihonLinkState.CREATED)
                }
            }
        return work.copy(
            state = MihonWorkState.APPLIED,
            links = nextLinks,
            result =
                MihonWorkResult(
                    chaptersApplied = applied,
                    chaptersUnmatched = work.chapters.size - matches.size,
                    categoriesAdded = added,
                ),
        )
    }

    /** Creates the links still pending in an applied personal session for the providers now connected. */
    private fun linkPending(
        owner: String,
        session: MihonImportSession,
    ) {
        val connections = trackers.connections(owner)
        val updated =
            store
                .works(session.id)
                .filter {
                    it.state == MihonWorkState.APPLIED &&
                        it.links.any { link -> link.state == MihonLinkState.PENDING }
                }.map { work ->
                    val libraryId = checkNotNull(work.target?.libraryId)
                    val key = TrackerWorkKey.Library(libraryId)
                    val existing = links.links(owner, key)
                    work.copy(
                        links =
                            work.links.map { link ->
                                val connection = connections.firstOrNull { it.provider == link.provider }
                                when {
                                    link.state != MihonLinkState.PENDING || connection == null -> {
                                        link
                                    }

                                    existing.any { it.connectionId == connection.id } -> {
                                        link.copy(state = MihonLinkState.KEPT_EXISTING)
                                    }

                                    else -> {
                                        links.save(
                                            owner,
                                            connection.id,
                                            key,
                                            TrackerWork(link.remoteId, link.remoteTitle.ifBlank { link.remoteId }, url = link.remoteUrl),
                                        )
                                        link.copy(state = MihonLinkState.CREATED)
                                    }
                                }
                            },
                    )
                }
        store.saveWorks(session.id, updated)
    }

    private fun checked(
        owner: String,
        session: MihonImportSession,
        credential: MihonCredential,
    ): MihonCredential {
        val secret = store.credential(session.id, credential.provider) ?: throw MihonFailure(MihonFailure.CREDENTIAL_NOT_FOUND)
        return try {
            val (account, _) = trackers.identifyImported(credential.provider, secret)
            val existing = trackers.connections(owner).firstOrNull { it.provider == credential.provider }
            val state =
                if (existing != null &&
                    existing.accountId != account.id
                ) {
                    MihonCredentialState.DIVERGENT
                } else {
                    MihonCredentialState.VALID
                }
            credential.copy(state = state, accountId = account.id, accountName = account.name)
        } catch (_: TrackerFailure) {
            credential.copy(state = MihonCredentialState.REJECTED)
        }
    }

    private fun credential(
        session: MihonImportSession,
        provider: String,
    ): MihonCredential =
        store.credentials(session.id).firstOrNull { it.provider == provider } ?: throw MihonFailure(MihonFailure.CREDENTIAL_NOT_FOUND)

    private fun target(entry: LibraryEntry) =
        MihonTarget(entry.identity.sourceId, entry.identity.mangaId, entry.libraryId, entry.snapshot.details.manga.title)

    private fun target(manga: Manga) = MihonTarget(manga.reference.sourceId, manga.reference.id, null, manga.title, manga.reference.json)

    private fun titleKey(title: String): String = Normalizer.normalize(title.trim().replace(TITLE_WHITESPACE, " "), Normalizer.Form.NFC)

    private fun recordAnalysis(
        sessionId: String,
        works: List<MihonImportWork>,
    ) = locked(sessionId) {
        checkAnalysisActive(sessionId)
        store.saveWorks(sessionId, works)
    }

    private fun checkAnalysisActive(id: String) {
        if (Thread.currentThread().isInterrupted || !analyses.containsKey(id)) throw CancellationException()
    }

    private fun ignored(
        backup: MihonBackup,
        kind: MihonImportKind,
    ): Map<String, Int> =
        if (kind == MihonImportKind.SERVER) {
            // The shared import leaves every personal field of the file out.
            backup.ignored +
                (PERSONAL_DATA to backup.works.count { it.chapters.isNotEmpty() || it.tracking.isNotEmpty() || it.categories.isNotEmpty() })
        } else {
            // A personal import never changes the server's work.
            val named = backup.works.count { it.favorite && customization(it) != null }
            if (named == 0) backup.ignored else backup.ignored + (MihonBackup.WORK_NAMES to named)
        }

    private fun number(value: Float): String? =
        value.takeIf { it >= 0f && it.isFinite() }?.let {
            java.math
                .BigDecimal(it.toString())
                .stripTrailingZeros()
                .toPlainString()
        }

    private fun view(session: MihonImportSession) =
        MihonImportView(
            session,
            store.works(session.id),
            if (session.kind == MihonImportKind.PERSONAL) store.credentials(session.id) else emptyList(),
        )

    private fun owned(
        owner: String,
        kind: MihonImportKind,
        id: String,
    ): MihonImportSession {
        val session = store.session(id)
        if (session == null || session.owner != owner || session.kind != kind || session.expiresAt <= now()) {
            throw MihonFailure(MihonFailure.SESSION_NOT_FOUND)
        }
        return session
    }

    private fun reviewing(
        owner: String,
        kind: MihonImportKind,
        id: String,
    ): MihonImportSession {
        val session = owned(owner, kind, id)
        if (session.state == MihonImportState.CONVERTING) throw MihonFailure(MihonFailure.CONVERSION_RUNNING)
        if (session.state != MihonImportState.REVIEW) throw MihonFailure(MihonFailure.INVALID_STATE)
        return session
    }

    private fun reload(session: MihonImportSession) = store.session(session.id) ?: throw MihonFailure(MihonFailure.SESSION_NOT_FOUND)

    private fun touch(session: MihonImportSession) = save(reload(session))

    private fun save(session: MihonImportSession): MihonImportSession {
        val next = session.copy(revision = session.revision + 1, updatedAt = now())
        if (!store.update(next)) throw MihonFailure(MihonFailure.INVALID_STATE)
        return next
    }

    private fun purgeExpired() {
        val time = now()
        for (expired in store.expired(time)) {
            locked(expired.id) {
                val session = store.session(expired.id)
                if (session != null && session.expiresAt <= time && session.state != MihonImportState.APPLYING) delete(session.id)
            }
        }
    }

    private fun delete(id: String) {
        store.delete(id)
        analyses[id]?.cancel(true)
    }

    private fun <T> locked(
        key: String,
        block: () -> T,
    ): T = synchronized(locks.computeIfAbsent(key) { Any() }) { block() }

    private companion object {
        val TITLE_WHITESPACE = Regex("[\\s\\p{Z}]+")
        const val BATCH = 500
        const val MAX_RESULTS = 30
        const val PERSONAL_DATA = "personalData"

        /** Mihon `syncId` → tracker provider of this application. */
        val PROVIDERS = mapOf(1 to "myanimelist", 2 to "anilist", 3 to "kitsu")
    }
}
