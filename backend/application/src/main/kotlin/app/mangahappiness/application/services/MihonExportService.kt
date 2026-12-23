package app.mangahappiness.application.services

import app.mangahappiness.application.MihonBackupCodec
import app.mangahappiness.application.SourceFailure
import app.mangahappiness.application.SourceRuntime
import app.mangahappiness.application.models.LocalWorkInput
import app.mangahappiness.application.models.MihonBackup
import app.mangahappiness.application.models.MihonCategory
import app.mangahappiness.application.models.MihonChapter
import app.mangahappiness.application.models.MihonExportItem
import app.mangahappiness.application.models.MihonHistory
import app.mangahappiness.application.models.MihonSource
import app.mangahappiness.application.models.MihonTracking
import app.mangahappiness.application.models.MihonWork
import app.mangahappiness.application.models.UpstreamWorkCandidate
import app.mangahappiness.application.stores.PersonalLibraryStore
import app.mangahappiness.application.stores.ReadingHistoryStore
import app.mangahappiness.application.stores.ReadingProgressStore
import app.mangahappiness.application.stores.TrackerLinkStore
import app.mangahappiness.domain.models.catalog.ChapterNumber
import app.mangahappiness.domain.models.catalog.MangaIdentity
import app.mangahappiness.domain.models.library.LibraryEntry
import app.mangahappiness.domain.models.progress.ReadingState
import app.mangahappiness.domain.models.source.SourceDescriptor
import app.mangahappiness.domain.models.tracker.TrackerWorkKey
import app.mangahappiness.domain.services.ReadingProgressBusinessService
import java.io.OutputStream
import java.util.UUID

/**
 * Exports the authenticated account's personal collection as a Mihon `.tachibk`: works whose
 * source declares an upstream source ID and `upstreamIdentity`, with URLs from `toUpstream`, the
 * chapters it converted (read state and last page), personal categories, reading history and the
 * account's own tracker links. Credentials and private preferences never go into the file, and
 * nothing is kept on the server.
 */
class MihonExportService(
    private val codec: MihonBackupCodec,
    private val runtime: SourceRuntime,
    private val sources: SourceService,
    private val personal: PersonalLibraryStore,
    private val progress: ReadingProgressStore,
    private val links: TrackerLinkStore,
    private val trackers: TrackerService,
    private val history: ReadingHistoryStore,
    private val newId: () -> String = { UUID.randomUUID().toString() },
) {
    /** Every work of the collection, with the reason it cannot be exported when it cannot. */
    fun preview(owner: String): List<MihonExportItem> = plan(owner).items

    /** Writes the export of [owner] to [output]. */
    fun export(
        owner: String,
        output: OutputStream,
    ) {
        val plan = plan(owner)
        val categories = personal.categories(owner).sortedBy { it.key }
        val order = categories.withIndex().associate { (index, category) -> category.id to index.toLong() }
        val memberships = personal.memberships(owner)
        val providers = trackers.connections(owner).associate { it.id to it.provider }
        val entries = plan.entries.filterKeys { libraryId -> plan.items.any { it.libraryId == libraryId && it.exportable } }
        val saved =
            progress
                .works(owner, entries.values.mapNotNull { it.binding }.toSet())
                .associateBy { it.chapter }
        val works =
            entries.values.map { entry ->
                val converted = checkNotNull(plan.converted[entry.libraryId])
                val manga = entry.snapshot.details.manga
                val chapters =
                    entry.chapters.withIndex().mapNotNull { (index, listed) ->
                        val url = converted.chapters[listed.chapter.reference.id] ?: return@mapNotNull null
                        val state = saved[ReadingProgressBusinessService.identity(listed.chapter)]
                        MihonChapter(
                            url = url,
                            name = listed.chapter.name,
                            read = state?.state == ReadingState.READ,
                            lastPageRead = state?.position?.sourcePage?.toLong() ?: 0,
                            chapterNumber = ChapterNumber.of(listed.chapter)?.value?.toFloat() ?: -1f,
                            sourceOrder = index.toLong(),
                        )
                    }
                val lastRead =
                    history.entry(owner, entry.libraryId)?.let { record ->
                        val listed = entry.chapter(record.chapter.chapterId)
                        if (listed == null || ReadingProgressBusinessService.identity(listed.chapter) != record.chapter) {
                            null
                        } else {
                            converted.chapters[record.chapter.chapterId]?.let { MihonHistory(it, record.readAt) }
                        }
                    }
                MihonWork(
                    source = checkNotNull(plan.upstream[entry.libraryId]),
                    url = checkNotNull(converted.url),
                    title = manga.title,
                    description = manga.description,
                    genres = manga.genres,
                    status = STATUS[manga.status] ?: 0,
                    thumbnailUrl = manga.coverUrl,
                    dateAdded = entry.addedAt,
                    favorite = true,
                    chapters = chapters,
                    categories = memberships[entry.libraryId].orEmpty().mapNotNull(order::get).sorted(),
                    tracking =
                        links.links(owner, TrackerWorkKey.Library(entry.libraryId)).mapNotNull { link ->
                            val syncId = SYNC_IDS[providers[link.connectionId]] ?: return@mapNotNull null
                            val media = link.remoteId.toLongOrNull() ?: return@mapNotNull null
                            MihonTracking(syncId, media, trackingUrl = link.remoteUrl.orEmpty(), title = link.remoteTitle)
                        },
                    history = listOfNotNull(lastRead),
                    // The common fields already show what the library shows; Komikku also marks what a person chose.
                    customTitle = manga.title.takeIf { entry.metadata.titleChosen },
                    customDescription = manga.description.orEmpty().takeIf { entry.metadata.descriptionChosen },
                    alternativeTitles = entry.metadata.alternativeTitles,
                )
            }
        val names = sources.sources().associate { it.primaryUpstreamSourceId to it.name }
        codec.write(
            MihonBackup(
                works = works,
                categories = categories.map { MihonCategory(it.name, checkNotNull(order[it.id])) },
                sources = works.map { it.source }.distinct().map { MihonSource(it, names[it.toString()].orEmpty()) },
            ),
            output,
        )
    }

    private class Plan(
        val items: List<MihonExportItem>,
        val entries: Map<String, LibraryEntry>,
        val upstream: Map<String, Long>,
        val converted: Map<String, UpstreamWorkCandidate>,
    )

    private fun plan(owner: String): Plan {
        val descriptors = sources.sources().associateBy { it.id }
        val entries = personal.works(owner).associateBy { it.libraryId }
        val reasons = mutableMapOf<String, String>()
        val upstream = mutableMapOf<String, Long>()
        val converted = mutableMapOf<String, UpstreamWorkCandidate>()
        val bySource = mutableMapOf<SourceDescriptor, MutableList<LibraryEntry>>()
        for (entry in entries.values) {
            val binding = entry.binding
            val descriptor = binding?.let { descriptors[it.sourceId] }
            // Exports carry the primary ID: `upstream.sourceId`, else the first accepted one.
            val upstreamId = descriptor?.primaryUpstreamSourceId?.toLongOrNull()
            when {
                binding == null || descriptor == null -> {
                    reasons[entry.libraryId] = UNBOUND
                }

                upstreamId == null -> {
                    reasons[entry.libraryId] = NO_UPSTREAM_ID
                }

                descriptor.upstreamIdentity !in SourceDescriptor.UPSTREAM_IDENTITY_MODES -> {
                    reasons[entry.libraryId] = NO_CONVERSION
                }

                else -> {
                    upstream[entry.libraryId] = upstreamId
                    bySource.getOrPut(descriptor) { mutableListOf() } += entry
                }
            }
        }
        for ((descriptor, list) in bySource) {
            for (batch in list.chunked(BATCH)) {
                val answers =
                    try {
                        runtime
                            .toUpstream(
                                descriptor.id,
                                checkNotNull(descriptor.upstreamIdentity),
                                batch.map {
                                    LocalWorkInput(
                                        it.libraryId,
                                        it.snapshot.details.manga.reference,
                                        it.metadata.sourceTitle,
                                        // A local chapter names no source chapter, so it has no upstream URL.
                                        it.chapters.filterNot { listed -> listed.local }.map { listed -> listed.chapter },
                                    )
                                },
                                "mihon-export-${newId()}",
                            ).associateBy { it.key }
                    } catch (_: SourceFailure) {
                        emptyMap()
                    }
                for (entry in batch) {
                    val answer = answers[entry.libraryId]
                    if (answer?.url == null) reasons[entry.libraryId] = CONVERSION_FAILED else converted[entry.libraryId] = answer
                }
            }
        }
        val items =
            entries.values
                .sortedBy {
                    it.snapshot.details.manga.title
                        .lowercase()
                }.map { entry ->
                    val answer = converted[entry.libraryId]
                    MihonExportItem(
                        entry.libraryId,
                        entry.snapshot.details.manga.title,
                        entry.binding?.sourceId,
                        reasons[entry.libraryId],
                        answer?.let { entry.chapters.count { listed -> it.chapters[listed.chapter.reference.id] == null } } ?: 0,
                    )
                }
        return Plan(items, entries, upstream, converted)
    }

    private companion object {
        const val BATCH = 500
        const val UNBOUND = "UNBOUND"
        const val NO_UPSTREAM_ID = "NO_UPSTREAM_ID"
        const val NO_CONVERSION = "NO_CONVERSION"
        const val CONVERSION_FAILED = "CONVERSION_FAILED"
        val SYNC_IDS = mapOf("myanimelist" to 1, "anilist" to 2, "kitsu" to 3)

        /** Mihon's `SManga` status codes. */
        val STATUS = mapOf("ongoing" to 1, "completed" to 2, "cancelled" to 5, "hiatus" to 6)
    }
}
