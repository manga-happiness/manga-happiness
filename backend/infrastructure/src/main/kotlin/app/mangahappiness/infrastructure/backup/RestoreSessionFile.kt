package app.mangahappiness.infrastructure.backup

import app.mangahappiness.application.models.RestoreAccount
import app.mangahappiness.application.models.RestoreChapterRef
import app.mangahappiness.application.models.RestoreFileHeader
import app.mangahappiness.application.models.RestoreImpact
import app.mangahappiness.application.models.RestoreJobRecord
import app.mangahappiness.application.models.RestoreLiveWork
import app.mangahappiness.application.models.RestoreOptions
import app.mangahappiness.application.models.RestoreOutput
import app.mangahappiness.application.models.RestoreOutputState
import app.mangahappiness.application.models.RestoreReport
import app.mangahappiness.application.models.RestoreSession
import app.mangahappiness.application.models.RestoreSource
import app.mangahappiness.application.models.RestoreSourceState
import app.mangahappiness.application.models.RestoreStep
import app.mangahappiness.application.models.RestoreWork
import app.mangahappiness.infrastructure.storage.CatalogJson
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** `session.json` and `report.json` of the restore work folder: the session state as plain JSON. */
internal object RestoreSessionFile {
    private val json =
        Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
        }

    fun encode(session: RestoreSession): String = json.encodeToString(SessionEntry.serializer(), SessionEntry.of(session))

    fun decode(text: String): RestoreSession = json.decodeFromString(SessionEntry.serializer(), text).domain()

    fun encodeReport(report: RestoreReport): String = json.encodeToString(ReportEntry.serializer(), ReportEntry.of(report))

    fun decodeReport(text: String): RestoreReport = json.decodeFromString(ReportEntry.serializer(), text).domain()

    @Serializable
    data class HeaderEntry(
        val createdAt: Long,
        val origin: String,
        val groups: List<String>,
        val encrypted: Boolean,
        val applicationVersion: String,
        val schemaVersion: String,
    ) {
        fun domain() = RestoreFileHeader(createdAt, origin, groups, encrypted, applicationVersion, schemaVersion)

        companion object {
            fun of(value: RestoreFileHeader) =
                HeaderEntry(value.createdAt, value.origin, value.groups, value.encrypted, value.applicationVersion, value.schemaVersion)
        }
    }

    @Serializable
    data class SourceEntry(
        val sourceId: String,
        val repositoryUrl: String?,
        val backupVersion: String,
        val backupHash: String,
        val offeredVersion: String?,
        val state: String,
        val reason: String?,
        val operationId: String?,
        val installedVersion: String?,
    ) {
        fun domain() =
            RestoreSource(
                sourceId,
                repositoryUrl,
                backupVersion,
                backupHash,
                offeredVersion,
                RestoreSourceState.valueOf(state),
                reason,
                operationId,
                installedVersion,
            )

        companion object {
            fun of(value: RestoreSource) =
                SourceEntry(
                    value.sourceId,
                    value.repositoryUrl,
                    value.backupVersion,
                    value.backupHash,
                    value.offeredVersion,
                    value.state.name,
                    value.reason,
                    value.operationId,
                    value.installedVersion,
                )
        }
    }

    @Serializable
    data class ChapterEntry(
        val chapterId: String,
        val name: String,
        val numberCanonical: String?,
        val key: String?,
    )

    @Serializable
    data class WorkEntry(
        val libraryId: String,
        val title: String,
        val sourceId: String?,
        val mangaId: String?,
        val chapters: List<ChapterEntry>,
        val selected: Boolean,
        val replacement: String?,
        val mangaSnapshot: String? = null,
        val titleChosen: Boolean = false,
    ) {
        fun domain() =
            RestoreWork(
                libraryId,
                title,
                sourceId,
                mangaId,
                chapters.map { RestoreChapterRef(it.chapterId, it.name, it.numberCanonical, it.key) },
                selected,
                replacement?.let(CatalogJson::details),
                mangaSnapshot?.let(CatalogJson::manga),
                titleChosen,
            )

        companion object {
            fun of(value: RestoreWork) =
                WorkEntry(
                    value.libraryId,
                    value.title,
                    value.sourceId,
                    value.mangaId,
                    value.chapters.map { ChapterEntry(it.chapterId, it.name, it.numberCanonical, it.key) },
                    value.selected,
                    value.replacement?.let(CatalogJson::encodeDetails),
                    value.mangaSnapshot?.let(CatalogJson::encodeManga),
                    value.titleChosen,
                )
        }
    }

    @Serializable
    data class JobEntry(
        val jobId: String,
        val libraryId: String?,
        val sourceId: String,
        val mangaId: String,
        val chapterId: String,
    )

    @Serializable
    data class OutputEntry(
        val jobId: String,
        val name: String,
        val sourceId: String?,
        val mangaId: String?,
        val chapterId: String?,
        val number: String?,
        val state: String,
        val reason: String?,
        val libraryId: String?,
        val targetChapterId: String?,
        val suggestedLibraryId: String?,
        val suggestedChapterId: String?,
    ) {
        fun domain() =
            RestoreOutput(
                jobId,
                name,
                sourceId,
                mangaId,
                chapterId,
                number,
                RestoreOutputState.valueOf(state),
                reason,
                libraryId,
                targetChapterId,
                suggestedLibraryId,
                suggestedChapterId,
            )

        companion object {
            fun of(value: RestoreOutput) =
                OutputEntry(
                    value.jobId,
                    value.name,
                    value.sourceId,
                    value.mangaId,
                    value.chapterId,
                    value.number,
                    value.state.name,
                    value.reason,
                    value.libraryId,
                    value.targetChapterId,
                    value.suggestedLibraryId,
                    value.suggestedChapterId,
                )
        }
    }

    @Serializable
    data class ReportEntry(
        val appliedAt: Long,
        val sourcesInstalled: List<String>,
        val sourcesFailed: List<SourceEntry>,
        val worksRestored: List<String>,
        val worksSkipped: List<String>,
        val unmatchedProgress: List<String>,
        val downloadsLinked: Int,
        val downloadsDeleted: Int,
        val pending: List<String>,
        val undone: Boolean = false,
        val groupsReplaced: List<String> = emptyList(),
        val groupsKept: List<String> = emptyList(),
        val removed: Map<String, Long> = emptyMap(),
        val sessionsEnded: Long = 0,
        val sourcesUninstalled: List<String> = emptyList(),
        val serverDefaultsDiscarded: List<String> = emptyList(),
        val personalDefaultsDiscarded: List<String> = emptyList(),
    ) {
        fun domain() =
            RestoreReport(
                appliedAt,
                sourcesInstalled,
                sourcesFailed.map { it.domain() },
                worksRestored,
                worksSkipped,
                unmatchedProgress,
                downloadsLinked,
                downloadsDeleted,
                pending,
                undone,
                groupsReplaced,
                groupsKept,
                removed,
                sessionsEnded,
                sourcesUninstalled,
                serverDefaultsDiscarded,
                personalDefaultsDiscarded,
            )

        companion object {
            fun of(value: RestoreReport) =
                ReportEntry(
                    value.appliedAt,
                    value.sourcesInstalled,
                    value.sourcesFailed.map(SourceEntry::of),
                    value.worksRestored,
                    value.worksSkipped,
                    value.unmatchedProgress,
                    value.downloadsLinked,
                    value.downloadsDeleted,
                    value.pending,
                    value.undone,
                    value.groupsReplaced,
                    value.groupsKept,
                    value.removed,
                    value.sessionsEnded,
                    value.sourcesUninstalled,
                    value.serverDefaultsDiscarded,
                    value.personalDefaultsDiscarded,
                )
        }
    }

    @Serializable
    data class AccountEntry(
        val publicId: String,
        val inFile: Boolean,
        val conflict: Boolean,
    )

    @Serializable
    data class OptionsEntry(
        val keepAccount: Boolean = true,
        val keptAccountGroups: List<String> = emptyList(),
        val keepSecrets: Boolean = false,
        val uninstallUnlisted: Boolean = false,
    )

    @Serializable
    data class ImpactEntry(
        val removed: Map<String, Long>,
        val sessionsEnding: Long,
        val administrator: Boolean = true,
        val serverDefaultsDiscarded: List<String> = emptyList(),
        val personalDefaultsDiscarded: List<String> = emptyList(),
    ) {
        fun domain() = RestoreImpact(removed, sessionsEnding, administrator, serverDefaultsDiscarded, personalDefaultsDiscarded)

        companion object {
            fun of(value: RestoreImpact) =
                ImpactEntry(
                    value.removed,
                    value.sessionsEnding,
                    value.administrator,
                    value.serverDefaultsDiscarded,
                    value.personalDefaultsDiscarded,
                )
        }
    }

    @Serializable
    data class LiveWorkEntry(
        val libraryId: String,
        val sourceId: String?,
        val mangaId: String?,
    )

    @Serializable
    data class SessionEntry(
        val id: String,
        val step: String,
        val keepDownloads: Boolean,
        val createdAt: Long,
        val header: HeaderEntry?,
        val counts: Map<String, Long>,
        val pending: List<String>,
        val sources: List<SourceEntry>,
        val works: List<WorkEntry>,
        val jobs: List<JobEntry>,
        val outputs: List<OutputEntry>,
        val report: ReportEntry?,
        val restorerId: String? = null,
        val account: AccountEntry? = null,
        val options: OptionsEntry = OptionsEntry(),
        val impact: ImpactEntry? = null,
        val liveWorks: List<LiveWorkEntry> = emptyList(),
    ) {
        fun domain() =
            RestoreSession(
                id,
                RestoreStep.valueOf(step),
                keepDownloads,
                createdAt,
                header?.domain(),
                counts,
                pending,
                sources.map { it.domain() },
                works.map { it.domain() },
                jobs.map { RestoreJobRecord(it.jobId, it.libraryId, it.sourceId, it.mangaId, it.chapterId) },
                outputs.map { it.domain() },
                report?.domain(),
                restorerId,
                account?.let { RestoreAccount(it.publicId, it.inFile, it.conflict) },
                RestoreOptions(options.keepAccount, options.keptAccountGroups.toSet(), options.keepSecrets, options.uninstallUnlisted),
                impact?.domain(),
                liveWorks.map { RestoreLiveWork(it.libraryId, it.sourceId, it.mangaId) },
            )

        companion object {
            fun of(value: RestoreSession) =
                SessionEntry(
                    value.id,
                    value.step.name,
                    value.keepDownloads,
                    value.createdAt,
                    value.header?.let(HeaderEntry::of),
                    value.counts,
                    value.pending,
                    value.sources.map(SourceEntry::of),
                    value.works.map(WorkEntry::of),
                    value.jobs.map { JobEntry(it.jobId, it.libraryId, it.sourceId, it.mangaId, it.chapterId) },
                    value.outputs.map(OutputEntry::of),
                    value.report?.let(ReportEntry::of),
                    value.restorerId,
                    value.account?.let { AccountEntry(it.publicId, it.inFile, it.conflict) },
                    value.options.let {
                        OptionsEntry(it.keepAccount, it.keptAccountGroups.sorted(), it.keepSecrets, it.uninstallUnlisted)
                    },
                    value.impact?.let(ImpactEntry::of),
                    value.liveWorks.map { LiveWorkEntry(it.libraryId, it.sourceId, it.mangaId) },
                )
        }
    }
}
