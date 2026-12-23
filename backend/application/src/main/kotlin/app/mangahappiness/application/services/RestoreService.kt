package app.mangahappiness.application.services

import app.mangahappiness.application.BackupChanges
import app.mangahappiness.application.BackupFailure
import app.mangahappiness.application.ChapterOutputAdoption
import app.mangahappiness.application.DistributionFailure
import app.mangahappiness.application.FileFailure
import app.mangahappiness.application.RestoreWorkspace
import app.mangahappiness.application.SourceFailure
import app.mangahappiness.application.SourceManagementFailure
import app.mangahappiness.application.models.ChapterMetadata
import app.mangahappiness.application.models.RestoreAdoptedOutput
import app.mangahappiness.application.models.RestoreFileHeader
import app.mangahappiness.application.models.RestoreOptions
import app.mangahappiness.application.models.RestoreOutput
import app.mangahappiness.application.models.RestoreOutputState
import app.mangahappiness.application.models.RestorePlan
import app.mangahappiness.application.models.RestoreReport
import app.mangahappiness.application.models.RestoreSession
import app.mangahappiness.application.models.RestoreSource
import app.mangahappiness.application.models.RestoreSourceState
import app.mangahappiness.application.models.RestoreStep
import app.mangahappiness.application.models.RestoreWork
import app.mangahappiness.application.stores.SettingsStore
import app.mangahappiness.domain.models.backup.BackupGroup
import app.mangahappiness.domain.models.catalog.ChapterNumber
import app.mangahappiness.domain.models.download.DownloadJob
import app.mangahappiness.domain.models.download.JobOrigin
import app.mangahappiness.domain.models.download.JobStatus
import app.mangahappiness.domain.models.download.WorkFolderOwner
import app.mangahappiness.domain.models.source.SourceReference
import app.mangahappiness.domain.models.source.lifecycle.InstallationStatus
import app.mangahappiness.domain.models.source.lifecycle.SourceOperationPhase
import app.mangahappiness.domain.services.OutputLayoutBusinessService
import java.io.IOException
import java.io.InputStream
import java.io.UncheckedIOException
import java.util.UUID

/**
 * Restoring a backup, for administrators: a durable session in steps (file and password, analysis,
 * sources, works, downloads, confirmation, report) that changes nothing of the server before the
 * confirmation, except the source installations the administrator confirmed. The restore replaces
 * exactly the groups the file contains; the sources, works and downloads steps appear only with
 * their groups. Applying stops the queue and the schedules, writes the restored database with its
 * completion marker and stops the process; the next start swaps the database. Only the sessions of
 * accounts removed, disabled or with another password end.
 */
class RestoreService(
    private val workspace: RestoreWorkspace,
    private val repositories: SourceRepositoryService,
    private val lifecycle: SourceLifecycleService,
    private val sources: SourceService,
    private val settings: SettingsStore,
    private val adoption: ChapterOutputAdoption,
    private val changes: BackupChanges,
    /** Stops the queue and every scheduled task before the state is replaced. */
    private val stopWork: () -> Unit,
    /** Ends the process in an orderly way once the marker is written; the container restarts it. */
    private val shutdown: () -> Unit,
    private val now: () -> Long = System::currentTimeMillis,
    private val newId: () -> String = { UUID.randomUUID().toString() },
    private val maxUploadBytes: Long = 16L * 1024 * 1024 * 1024,
    /** The folder of a restored work by its library id and name: the one it already has on this server, if any. */
    private val folderName: (libraryId: String, title: String) -> String = { libraryId, title ->
        OutputLayoutBusinessService.folder(title, WorkFolderOwner.Library(libraryId)).name
    },
) {
    /** The current session with the progress of running installations, or null. */
    @Synchronized
    fun current(): RestoreSession? {
        val session = workspace.session() ?: return null
        if (session.sources.none { it.state == RestoreSourceState.INSTALLING }) return session
        return advanceWhenInstalled(save(session.copy(sources = session.sources.map(::progress))))
    }

    fun report(): RestoreReport? = workspace.report()

    fun undoAvailable(): Boolean = workspace.undoAvailable()

    /**
     * Starts a session for the administrator [restorerId]; "Manter downloads" is chosen now and kept
     * until the end (it only matters when the file has the server library or download records).
     */
    @Synchronized
    fun start(
        keepDownloads: Boolean,
        restorerId: String? = null,
    ): RestoreSession = save(workspace.begin(newId(), keepDownloads, now()).copy(restorerId = restorerId))

    /** Receives the backup file of the session. */
    @Synchronized
    fun upload(input: InputStream): RestoreFileHeader {
        val session = step(RestoreStep.FILE)
        val header = workspace.receive(input, maxUploadBytes)
        save(session.copy(header = header))
        return header
    }

    /** Opens the uploaded file with [password] and analyses it; a wrong password reveals nothing. */
    @Synchronized
    fun open(password: String?): RestoreSession {
        val session = step(RestoreStep.FILE)
        if (session.header == null) throw BackupFailure(BackupFailure.RESTORE_INVALID_STEP)
        val prepared = workspace.prepare(password, session.restorerId)
        val referenced =
            prepared.sources.map { reference ->
                // A source already installed here counts as installed, with or without a repository.
                val installed = installedVersion(reference.sourceId)
                RestoreSource(
                    sourceId = reference.sourceId,
                    repositoryUrl = reference.repositoryUrl,
                    backupVersion = reference.version,
                    backupHash = reference.hash,
                    state =
                        when {
                            installed != null -> RestoreSourceState.INSTALLED
                            reference.repositoryUrl == null -> RestoreSourceState.FAILED
                            else -> RestoreSourceState.PENDING
                        },
                    reason = if (installed == null && reference.repositoryUrl == null) RestoreSource.LOCAL_FILE else null,
                    installedVersion = installed,
                )
            }
        return save(
            session.copy(
                step = RestoreStep.ANALYSIS,
                counts = prepared.counts,
                pending = prepared.pending,
                sources = referenced,
                works = prepared.works,
                jobs = prepared.jobs,
                account = prepared.account,
                liveWorks = prepared.liveWorks,
                options =
                    RestoreOptions(
                        keptAccountGroups = ACCOUNT_GROUPS.filterTo(mutableSetOf()) { it in session.groups },
                    ),
            ),
        )
    }

    /**
     * Changes the choices of the session after the analysis: keeping the restorer's own account (and
     * which of the file's account groups keep its rows), keeping the current secrets and uninstalling
     * the sources the backup does not list. At the confirmation the impact is computed again.
     */
    @Synchronized
    fun options(options: RestoreOptions): RestoreSession {
        val session = workspace.session() ?: throw BackupFailure(BackupFailure.RESTORE_NOT_FOUND)
        if (session.step !in OPTION_STEPS) throw BackupFailure(BackupFailure.RESTORE_INVALID_STEP)
        if (options.keptAccountGroups.any { it !in ACCOUNT_GROUPS || it !in session.groups }) {
            throw BackupFailure(BackupFailure.RESTORE_INVALID_SELECTION)
        }
        val updated = session.copy(options = options)
        return save(if (session.step == RestoreStep.CONFIRM) withImpact(updated) else updated)
    }

    /**
     * Goes to the sources step with the versions the repositories offer now, read without registering
     * anything; without "Repositórios e fontes" in the file, straight to the next step that applies.
     */
    @Synchronized
    fun reviewSources(): RestoreSession {
        val session = step(RestoreStep.ANALYSIS)
        if (!session.has(SOURCES)) return afterSources(session)
        val offered =
            session.sources.map { source ->
                if (source.state != RestoreSourceState.PENDING || source.repositoryUrl == null) return@map source
                val installed = installedVersion(source.sourceId)
                try {
                    val offer =
                        repositories
                            .preview(source.repositoryUrl, workspace.repositoryHeaders(source.repositoryUrl))
                            .firstOrNull { it.descriptor.id == source.sourceId }
                    source.copy(offeredVersion = offer?.descriptor?.version, installedVersion = installed)
                } catch (failure: DistributionFailure) {
                    source.copy(reason = distributionReason(failure), installedVersion = installed)
                } catch (_: RuntimeException) {
                    source.copy(reason = RestoreSource.REPOSITORY_UNAVAILABLE, installedVersion = installed)
                }
            }
        return advanceWhenInstalled(save(session.copy(step = RestoreStep.SOURCES, sources = offered)))
    }

    /**
     * Goes on to the next step by itself once no source is left to install: every one installed, left
     * out by the administrator or impossible to install (a local file). A failed installation keeps
     * the step so its reason shows and it can be tried again.
     */
    private fun advanceWhenInstalled(session: RestoreSession): RestoreSession {
        if (session.step != RestoreStep.SOURCES) return session
        val done =
            session.sources.all {
                it.state == RestoreSourceState.INSTALLED ||
                    (it.state == RestoreSourceState.FAILED && it.reason in SETTLED_REASONS)
            }
        return if (done) afterSources(session) else session
    }

    /**
     * Installs the confirmed sources from the backup's repositories with the existing source
     * operations; the others are left out. A source already installed here counts as installed. The
     * same version with another package hash is refused as an integrity failure.
     */
    @Synchronized
    fun install(sourceIds: Set<String>): RestoreSession {
        val session = step(RestoreStep.SOURCES)
        if (session.sources.any { it.state == RestoreSourceState.INSTALLING }) throw BackupFailure(BackupFailure.RESTORE_SOURCES_RUNNING)
        val updated =
            session.sources.map { source ->
                when {
                    source.state == RestoreSourceState.INSTALLED -> source
                    source.repositoryUrl == null -> source
                    source.sourceId !in sourceIds -> source.copy(state = RestoreSourceState.FAILED, reason = RestoreSource.NOT_CONFIRMED)
                    else -> installOne(source)
                }
            }
        changes.changed()
        return advanceWhenInstalled(save(session.copy(sources = updated)))
    }

    /** Leaves the sources step; works whose source is not installed start unchecked. */
    @Synchronized
    fun finishSources(): RestoreSession {
        val session = current() ?: throw BackupFailure(BackupFailure.RESTORE_NOT_FOUND)
        if (session.step != RestoreStep.SOURCES) throw BackupFailure(BackupFailure.RESTORE_INVALID_STEP)
        if (session.sources.any { it.state == RestoreSourceState.INSTALLING }) throw BackupFailure(BackupFailure.RESTORE_SOURCES_RUNNING)
        return afterSources(session)
    }

    /** The works step with the file's library (works whose source is not installed start unchecked), else the next one. */
    private fun afterSources(session: RestoreSession): RestoreSession {
        if (!session.has(SERVER_LIBRARY)) return afterWorks(session)
        val installed = installedSources(session)
        val works = session.works.map { it.copy(selected = it.selected && it.targetSourceId in installed) }
        return save(session.copy(step = RestoreStep.WORKS, works = works))
    }

    /** The downloads step with "Manter downloads" when the file has the library or download records, else the confirmation. */
    private fun afterWorks(session: RestoreSession): RestoreSession {
        if (!reviewsDownloads(session) || !session.keepDownloads) return save(withImpact(session.copy(step = RestoreStep.CONFIRM)))
        return save(session.copy(step = RestoreStep.DOWNLOADS, outputs = match(session)))
    }

    /** The session with what applying would remove outside the replaced groups. */
    private fun withImpact(session: RestoreSession): RestoreSession =
        session.copy(impact = workspace.impact(session.groups, session.options, session.account))

    /** Checks or unchecks a work; a checked work must use an installed source. */
    @Synchronized
    fun select(
        libraryId: String,
        selected: Boolean,
    ): RestoreSession {
        val session = step(RestoreStep.WORKS)
        val installed = installedSources(session)
        return save(
            session.copy(
                works =
                    session.works.map { work ->
                        if (work.libraryId != libraryId) return@map work
                        if (selected && work.targetSourceId !in installed) throw BackupFailure(BackupFailure.RESTORE_INVALID_SELECTION)
                        work.copy(selected = selected)
                    },
            ),
        )
    }

    /**
     * Moves a work to [mangaId] of [sourceId], found with the normal search: the chapter list comes
     * from that source now, and reading progress follows the canonical numbers when applied. The
     * work keeps its library id, so personal collections and tracker links stay attached.
     */
    fun replaceSource(
        libraryId: String,
        sourceId: String,
        mangaId: String,
    ): RestoreSession {
        val session = synchronized(this) { step(RestoreStep.WORKS) }
        if (session.works.none { it.libraryId == libraryId }) throw BackupFailure(BackupFailure.RESTORE_INVALID_SELECTION)
        if (sourceId !in installedSources(session)) throw BackupFailure(BackupFailure.RESTORE_INVALID_SELECTION)
        val details = sources.details(sourceId, mangaId).details
        if (details.chapters.isEmpty()) throw SourceFailure("NO_CHAPTERS")
        synchronized(this) {
            val current = step(RestoreStep.WORKS)
            return save(
                current.copy(
                    works =
                        current.works.map {
                            if (it.libraryId == libraryId) it.copy(replacement = details, selected = true) else it
                        },
                ),
            )
        }
    }

    /** Leaves the works step: to the downloads with "Manter downloads", else to the confirmation. */
    @Synchronized
    fun finishWorks(): RestoreSession {
        val session = step(RestoreStep.WORKS)
        val installed = installedSources(session)
        if (session.works.any { it.selected && it.targetSourceId !in installed }) {
            throw BackupFailure(
                BackupFailure.RESTORE_INVALID_SELECTION,
            )
        }
        return afterWorks(session)
    }

    /**
     * Assigns outputs by hand to a chapter of a checked work ([chapterId] null leaves them pending), or
     * marks them for deletion with [delete]; several outputs can share one call.
     */
    @Synchronized
    fun assign(
        jobIds: Set<String>,
        libraryId: String?,
        chapterId: String?,
        delete: Boolean = false,
    ): RestoreSession {
        val session = step(RestoreStep.DOWNLOADS)
        val work = libraryId?.let { id -> session.works.firstOrNull { it.libraryId == id && it.selected } }
        if (libraryId != null && (work == null || chapterId == null || chapterId !in chapterIds(work))) {
            throw BackupFailure(BackupFailure.RESTORE_INVALID_SELECTION)
        }
        return save(
            session.copy(
                outputs =
                    session.outputs.map { output ->
                        if (output.jobId !in jobIds || output.state == RestoreOutputState.LINKED ||
                            output.state == RestoreOutputState.ADOPTED || output.reason == RestoreOutput.WORK_REMOVED
                        ) {
                            return@map output
                        }
                        when {
                            delete -> {
                                output.copy(state = RestoreOutputState.DELETE, libraryId = null, targetChapterId = null)
                            }

                            work != null -> {
                                output.copy(
                                    state = RestoreOutputState.ASSIGNED,
                                    libraryId = work.libraryId,
                                    targetChapterId = chapterId,
                                )
                            }

                            else -> {
                                output.copy(state = RestoreOutputState.PENDING, libraryId = null, targetChapterId = null)
                            }
                        }
                    },
            ),
        )
    }

    /** Accepts every suggestion by canonical number for the outputs still pending. */
    @Synchronized
    fun acceptSuggestions(): RestoreSession {
        val session = step(RestoreStep.DOWNLOADS)
        return save(
            session.copy(
                outputs =
                    session.outputs.map { output ->
                        if (output.state == RestoreOutputState.PENDING && output.suggestedLibraryId != null) {
                            output.copy(
                                state = RestoreOutputState.ASSIGNED,
                                libraryId = output.suggestedLibraryId,
                                targetChapterId = output.suggestedChapterId,
                            )
                        } else {
                            output
                        }
                    },
            ),
        )
    }

    @Synchronized
    fun finishDownloads(): RestoreSession = save(withImpact(step(RestoreStep.DOWNLOADS).copy(step = RestoreStep.CONFIRM)))

    /**
     * How many outputs applying deletes: none when the file has neither the library nor download
     * records, every one without "Manter downloads", else those left without a link.
     */
    fun deletions(session: RestoreSession): Int =
        when {
            !reviewsDownloads(session) -> 0
            !session.keepDownloads -> workspace.outputs().size
            else -> session.outputs.count { it.state == RestoreOutputState.PENDING || it.state == RestoreOutputState.DELETE }
        }

    /** True when the file has the server library or download records, so the downloads are reviewed. */
    private fun reviewsDownloads(session: RestoreSession): Boolean = session.has(SERVER_LIBRARY) || session.has(DOWNLOAD_RECORDS)

    /**
     * Applies the restore: refuses a result without an enabled administrator, stops the queue and
     * schedules, adopts the outputs assigned by hand through the import pipeline, writes the safety
     * copy, the restored database and the marker, then ends the process.
     */
    @Synchronized
    fun apply(): RestoreSession {
        val session = step(RestoreStep.CONFIRM)
        if (session.impact?.administrator == false) throw BackupFailure(BackupFailure.RESTORE_NO_ADMIN)
        stopWork()
        val installed = installedSources(session)
        val reviewed = reviewsDownloads(session)
        val keep = reviewed && session.keepDownloads
        val outputs = if (keep) session.outputs else emptyList()
        val reassigned = mutableListOf<RestoreAdoptedOutput>()
        val failedAssignments = mutableListOf<String>()
        for (output in outputs.filter { it.state == RestoreOutputState.ASSIGNED }) {
            val adopted = adoptAssigned(session, output)
            if (adopted == null) failedAssignments += output.jobId else reassigned += adopted
        }
        val deletions =
            if (!reviewed) {
                emptyList()
            } else if (!keep) {
                workspace.outputs().map { it.jobId }
            } else {
                outputs
                    .filter {
                        it.state == RestoreOutputState.PENDING || it.state == RestoreOutputState.DELETE ||
                            it.state == RestoreOutputState.ASSIGNED
                    }.map { it.jobId }
            }
        val kept = outputs.filter { it.state == RestoreOutputState.LINKED || it.state == RestoreOutputState.ADOPTED }
        val report =
            RestoreReport(
                appliedAt = now(),
                sourcesInstalled = session.sources.filter { it.sourceId in installed }.map { it.sourceId },
                sourcesFailed = session.sources.filter { it.sourceId !in installed },
                worksRestored = if (session.has(SERVER_LIBRARY)) session.works.filter { it.selected }.map { it.title } else emptyList(),
                worksSkipped = if (session.has(SERVER_LIBRARY)) session.works.filter { !it.selected }.map { it.title } else emptyList(),
                unmatchedProgress = emptyList(),
                downloadsLinked = kept.size + reassigned.size,
                downloadsDeleted = deletions.size - reassigned.size,
                pending = session.pending,
                groupsReplaced = GROUPS.filter(session::has),
                groupsKept = GROUPS.filterNot(session::has),
            )
        val plan =
            RestorePlan(
                works = session.works,
                installedSources = installed.toList(),
                keepDownloads = keep,
                linked = kept.filter { it.state == RestoreOutputState.LINKED },
                adopted = kept.filter { it.state == RestoreOutputState.ADOPTED },
                reassigned = reassigned,
                deletions = deletions,
                report = report,
                groups = session.groups,
                options = session.options,
                account = session.account,
                downloads = reviewed,
                listedSources = session.sources.map { it.sourceId },
            )
        try {
            workspace.apply(plan)
        } catch (failure: Throwable) {
            reassigned.forEach { runCatching { adoption.discardUnregistered(it.job.id) } }
            throw failure
        }
        val applying = save(session.copy(step = RestoreStep.APPLYING))
        changes.changed()
        shutdown()
        return applying
    }

    /** Cancels the session before the confirmation; confirmed installations stay. */
    @Synchronized
    fun cancel() {
        val session = workspace.session() ?: return
        if (session.step == RestoreStep.APPLYING) throw BackupFailure(BackupFailure.RESTORE_INVALID_STEP)
        workspace.discard()
        changes.changed()
    }

    /** Puts the state from before the last restore back at the next start, keeping downloads already deleted deleted. */
    @Synchronized
    fun undo() {
        if (!workspace.undoAvailable()) throw BackupFailure(BackupFailure.UNDO_UNAVAILABLE)
        val session = workspace.session()
        if (session != null && session.step != RestoreStep.REPORT) throw BackupFailure(BackupFailure.RESTORE_IN_PROGRESS)
        stopWork()
        workspace.requestUndo()
        changes.changed()
        shutdown()
    }

    private fun adoptAssigned(
        session: RestoreSession,
        output: RestoreOutput,
    ): RestoreAdoptedOutput? {
        val work = session.works.first { it.libraryId == output.libraryId }
        val replacement = work.replacement
        val sourceId = checkNotNull(work.targetSourceId)
        val mangaId = replacement?.manga?.reference?.id ?: checkNotNull(work.mangaId)
        val chapter =
            replacement?.chapters?.firstOrNull { it.reference.id == output.targetChapterId }?.let {
                Triple(it.name, ChapterNumber.of(it)?.text, null as String?)
            } ?: work.chapters.first { it.chapterId == output.targetChapterId }.let { Triple(it.name, it.numberCanonical, it.key) }
        val (sessionId, item) = workspace.stage(output.jobId) ?: return null
        val time = now()
        val manga = replacement?.manga?.let { if (work.titleChosen) it.copy(title = work.title) else it } ?: work.mangaSnapshot
        val job =
            DownloadJob(
                id = newId(),
                sourceId = sourceId,
                mangaId = mangaId,
                chapterId = checkNotNull(output.targetChapterId),
                mangaTitle = manga?.title ?: work.title,
                chapterName = chapter.first,
                chapterReference = SourceReference(sourceId, checkNotNull(output.targetChapterId), "{}"),
                options = settings.settings().outputOptions(),
                status = JobStatus.COMPLETED,
                createdAt = time,
                updatedAt = time,
                mangaSnapshot = manga,
                libraryId = work.libraryId,
                chapterNumber = chapter.second,
                origin = JobOrigin.MANUAL,
                chapterKey = chapter.third,
            )
        return try {
            val metadata = ChapterMetadata.fromJob(job, sources.language(sourceId))
            RestoreAdoptedOutput(job, adoption.adopt(job, sessionId, item, metadata, folderName(work.libraryId, job.mangaTitle)))
        } catch (_: FileFailure) {
            null
        } catch (_: IOException) {
            null
        } catch (_: UncheckedIOException) {
            null
        } finally {
            workspace.unstage(sessionId)
        }
    }

    /** Links each output found to a checked work by its download record or manifest identity. */
    private fun match(session: RestoreSession): List<RestoreOutput> {
        val records = session.jobs.associateBy { it.jobId }
        val installed = installedSources(session)
        return workspace.outputs().map { scanned ->
            val base =
                RestoreOutput(
                    scanned.jobId,
                    scanned.name,
                    scanned.sourceId,
                    scanned.mangaId,
                    scanned.chapterId,
                    scanned.number,
                    RestoreOutputState.PENDING,
                )
            if (scanned.sourceId == null || scanned.mangaId == null || scanned.chapterId == null) {
                return@map base.copy(reason = RestoreOutput.NO_IDENTITY)
            }
            val work = session.works.firstOrNull { it.sourceId == scanned.sourceId && it.mangaId == scanned.mangaId }
            if ((work == null || !work.selected) && removedByRestore(session, scanned.sourceId, scanned.mangaId)) {
                return@map base.copy(state = RestoreOutputState.DELETE, reason = RestoreOutput.WORK_REMOVED)
            }
            when {
                work == null -> {
                    val reason = if (scanned.sourceId in installed) RestoreOutput.WORK_NOT_IN_BACKUP else RestoreOutput.SOURCE_NOT_RESTORED
                    base.copy(reason = reason)
                }

                !work.selected -> {
                    base.copy(reason = RestoreOutput.WORK_UNSELECTED)
                }

                work.replacement != null -> {
                    val suggestion =
                        work.replacement.chapters.firstOrNull {
                            ChapterNumber.of(it)?.text != null &&
                                ChapterNumber.of(it)?.text == scanned.number
                        }
                    base.copy(
                        reason = RestoreOutput.SOURCE_CHANGED,
                        suggestedLibraryId = suggestion?.let { work.libraryId },
                        suggestedChapterId = suggestion?.reference?.id,
                    )
                }

                work.chapters.none { it.chapterId == scanned.chapterId } -> {
                    base.copy(reason = RestoreOutput.WORK_NOT_IN_BACKUP)
                }

                else -> {
                    val state = if (records[scanned.jobId] != null) RestoreOutputState.LINKED else RestoreOutputState.ADOPTED
                    base.copy(state = state, libraryId = work.libraryId, targetChapterId = scanned.chapterId)
                }
            }
        }
    }

    /** True when the live library has the work of [sourceId]/[mangaId] and the restored one will not. */
    private fun removedByRestore(
        session: RestoreSession,
        sourceId: String,
        mangaId: String,
    ): Boolean {
        if (!session.has(SERVER_LIBRARY)) return false
        val live = session.liveWorks.firstOrNull { it.sourceId == sourceId && it.mangaId == mangaId } ?: return false
        return session.works.none { it.libraryId == live.libraryId && it.selected }
    }

    private fun chapterIds(work: RestoreWork): Set<String> =
        work.replacement?.chapters?.mapTo(mutableSetOf()) { it.reference.id } ?: work.chapters.mapTo(mutableSetOf()) { it.chapterId }

    private fun installOne(source: RestoreSource): RestoreSource {
        val url = checkNotNull(source.repositoryUrl)
        if (installedVersion(source.sourceId) != null) {
            return source.copy(state = RestoreSourceState.INSTALLED, reason = null, installedVersion = installedVersion(source.sourceId))
        }
        return try {
            // Reading the index first tells a missing header apart from an unreachable repository.
            repositories.preview(url, workspace.repositoryHeaders(url))
            val repository =
                repositories.repositories().firstOrNull { it.url == url }
                    ?: repositories.register(url, workspace.repositoryHeaders(url).ifEmpty { null })
            val refreshed = repositories.refresh(repository.id)
            refreshed.errorCode?.let { code -> return source.copy(state = RestoreSourceState.FAILED, reason = repositoryReason(code)) }
            val offer =
                repositories.offers(repository.id).firstOrNull { it.source.descriptor.id == source.sourceId }
                    ?: return source.copy(state = RestoreSourceState.FAILED, reason = RestoreSource.NOT_OFFERED)
            val offered = offer.source
            val failed = source.copy(state = RestoreSourceState.FAILED, offeredVersion = offered.descriptor.version)
            when {
                offered.descriptor.version == source.backupVersion && offered.hash != source.backupHash -> {
                    failed.copy(reason = RestoreSource.INTEGRITY)
                }

                !offered.compatible -> {
                    failed.copy(reason = RestoreSource.INCOMPATIBLE)
                }

                else -> {
                    val operation = lifecycle.install(offer.id, offer.catalogRevision, newId())
                    progress(
                        source.copy(
                            state = RestoreSourceState.INSTALLING,
                            reason = null,
                            operationId = operation.id,
                            offeredVersion = offered.descriptor.version,
                        ),
                    )
                }
            }
        } catch (failure: SourceManagementFailure) {
            source.copy(state = RestoreSourceState.FAILED, reason = repositoryReason(failure.code))
        } catch (failure: DistributionFailure) {
            source.copy(state = RestoreSourceState.FAILED, reason = distributionReason(failure))
        }
    }

    private fun progress(source: RestoreSource): RestoreSource {
        if (source.state != RestoreSourceState.INSTALLING) return source
        val operation = runCatching { lifecycle.operation(checkNotNull(source.operationId)) }.getOrNull()
        return when (operation?.phase) {
            // Installed only once the runtime reports the installation ready for use.
            SourceOperationPhase.SUCCEEDED -> {
                installedVersion(source.sourceId)?.let { source.copy(state = RestoreSourceState.INSTALLED, installedVersion = it) }
                    ?: source
            }

            SourceOperationPhase.FAILED, SourceOperationPhase.CANCELLED, null -> {
                source.copy(state = RestoreSourceState.FAILED, reason = RestoreSource.INSTALL_FAILED)
            }

            else -> {
                source
            }
        }
    }

    /** The sources ready here: installed in this session or before it. */
    private fun installedSources(session: RestoreSession): Set<String> =
        lifecycle
            .installations()
            .filter { it.status == InstallationStatus.READY }
            .mapTo(mutableSetOf()) { it.sourceId } +
            session.sources.filter { it.state == RestoreSourceState.INSTALLED }.map { it.sourceId }

    private fun installedVersion(sourceId: String): String? =
        lifecycle
            .installations()
            .firstOrNull { it.sourceId == sourceId && it.status == InstallationStatus.READY }
            ?.source
            ?.descriptor
            ?.version

    private fun distributionReason(failure: DistributionFailure): String =
        if (failure.httpStatus == 401 || failure.httpStatus == 403) RestoreSource.HEADERS_MISSING else repositoryReason(failure.code)

    private fun repositoryReason(code: String): String =
        when (code) {
            in HEADER_FAILURES -> RestoreSource.HEADERS_MISSING
            else -> RestoreSource.REPOSITORY_UNAVAILABLE
        }

    private fun step(expected: RestoreStep): RestoreSession {
        val session = workspace.session() ?: throw BackupFailure(BackupFailure.RESTORE_NOT_FOUND)
        if (session.step != expected) throw BackupFailure(BackupFailure.RESTORE_INVALID_STEP)
        return session
    }

    private fun save(session: RestoreSession): RestoreSession {
        workspace.save(session)
        changes.changed()
        return session
    }

    private companion object {
        const val SOURCES = "sources"
        const val SERVER_LIBRARY = "server-library"
        const val DOWNLOAD_RECORDS = "download-records"
        val GROUPS = BackupGroup.entries.map { it.id }

        /** The groups kept per account, which need "Usuários". */
        val ACCOUNT_GROUPS =
            BackupGroup.entries
                .filter { BackupGroup.USERS in it.prerequisites() }
                .map { it.id }
                .toSet()
        val SETTLED_REASONS = setOf(RestoreSource.NOT_CONFIRMED, RestoreSource.LOCAL_FILE)
        val OPTION_STEPS = setOf(RestoreStep.ANALYSIS, RestoreStep.SOURCES, RestoreStep.WORKS, RestoreStep.DOWNLOADS, RestoreStep.CONFIRM)
        val HEADER_FAILURES = setOf("REPOSITORY_AUTHENTICATION_REQUIRED", "REPOSITORY_ACCESS_DENIED", "REPOSITORY_HEADERS_UNAVAILABLE")
    }
}
