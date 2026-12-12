package app.mangahappiness.application.services

import app.mangahappiness.application.WorkLog
import app.mangahappiness.application.models.DomainEvent
import app.mangahappiness.application.repositories.LibraryRepository
import app.mangahappiness.application.stores.CategoryStore
import app.mangahappiness.application.stores.LibraryAutomationStore
import app.mangahappiness.application.stores.QueueStore
import app.mangahappiness.domain.models.library.LibraryEntry
import app.mangahappiness.domain.models.webhook.WebhookEvent
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.time.Instant

/**
 * Template contexts of webhook events, built from the data of the event when it is dispatched.
 * Every context has `event`, `trigger` and `timestamp`; work events add `work`, discoveries add
 * `chapters`, download events `download` and interventions `intervention`. Links use the public
 * base of the application ([publicBase]): its public origin and deployment prefix.
 */
class WebhookContexts(
    private val library: LibraryRepository,
    private val queue: QueueStore,
    private val automation: LibraryAutomationStore,
    private val categories: CategoryStore,
    private val publicBase: String,
    private val log: WorkLog = WorkLog.NONE,
) {
    /** The context of [event] and the library work it concerns, or null when its data is gone. */
    fun of(event: DomainEvent): Pair<Map<String, Any?>, String?>? {
        val kind = WebhookEvent.fromWire(event.kind)
        val base = mutableMapOf<String, Any?>("event" to kind.wire, "timestamp" to Instant.ofEpochMilli(event.createdAt).toString())
        return when (kind) {
            WebhookEvent.CHAPTERS_DISCOVERED -> {
                val discovery = automation.discovery(event.payload["discoveryId"] as? String ?: return null) ?: return null
                val entry = library.entryById(discovery.libraryId) ?: return null
                base["trigger"] = discovery.origin.name.lowercase()
                base["work"] = work(entry)
                base["chapters"] =
                    discovery.chapters.map {
                        mapOf(
                            "id" to it.reference.id,
                            "name" to it.name,
                            "number" to it.number,
                            "link" to link("/read/${seg(it.reference.sourceId)}/${seg(it.mangaId)}/${seg(it.reference.id)}"),
                        )
                    }
                base["count"] = discovery.chapters.size
                base to entry.libraryId
            }

            WebhookEvent.DOWNLOAD_STARTED,
            WebhookEvent.DOWNLOAD_FINISHED,
            WebhookEvent.DOWNLOAD_COMPLETED_IN_MY_LIBRARY,
            WebhookEvent.NEW_CHAPTER_DOWNLOADED,
            -> {
                val download = download(event.payload) ?: return null
                val libraryId = if (kind == WebhookEvent.DOWNLOAD_COMPLETED_IN_MY_LIBRARY) event.libraryId else download.libraryId
                val entry = libraryId?.let(library::entryById)
                base["trigger"] = download.origin.lowercase()
                entry?.let { base["work"] = work(it) }
                    ?: run {
                        base["work"] =
                            mapOf("title" to download.mangaTitle, "sourceId" to download.sourceId, "categories" to emptyList<String>())
                    }
                base["download"] =
                    mapOf(
                        "id" to download.id,
                        "status" to download.status,
                        "chapterName" to download.chapterName,
                        "chapterNumber" to download.chapterNumber,
                        "origin" to download.origin,
                        "error" to download.errorCode,
                        "link" to link("/read/${seg(download.sourceId)}/${seg(download.mangaId)}/${seg(download.chapterId)}"),
                    )
                base to entry?.libraryId
            }

            WebhookEvent.INTERVENTION_REQUIRED -> {
                val id = event.payload["interventionId"] as? String ?: return null
                val intervention = queue.interventions().firstOrNull { it.id == id } ?: return null
                base["trigger"] = "source"
                base["intervention"] =
                    mapOf(
                        "id" to intervention.id,
                        "sourceId" to intervention.sourceId,
                        "reason" to intervention.reason,
                        "link" to link("/interventions/${seg(intervention.id)}"),
                    )
                base to null
            }
        }
    }

    /** The job data a download event renders. */
    private class Download(
        val id: String,
        val status: String,
        val origin: String,
        val sourceId: String,
        val mangaId: String,
        val chapterId: String,
        val mangaTitle: String,
        val chapterName: String,
        val chapterNumber: String?,
        val errorCode: String?,
        val libraryId: String?,
    )

    /** The job data recorded in a download event's [payload], as it was when the event happened. */
    private fun download(payload: Map<String, Any?>): Download? =
        Download(
            payload["jobId"] as? String ?: return null,
            payload["status"] as? String ?: return null,
            payload["origin"] as? String ?: return null,
            payload["sourceId"] as? String ?: return null,
            payload["mangaId"] as? String ?: return null,
            payload["chapterId"] as? String ?: return null,
            payload["mangaTitle"] as? String ?: return null,
            payload["chapterName"] as? String ?: return null,
            payload["chapterNumber"] as? String,
            payload["errorCode"] as? String,
            payload["libraryId"] as? String,
        )

    /** Sample data of [event], for validation, previews and tests. */
    fun sample(event: WebhookEvent): Map<String, Any?> {
        val base =
            mutableMapOf<String, Any?>(
                "event" to event.wire,
                "trigger" to "manual",
                "timestamp" to "2026-01-01T12:00:00Z",
                "work" to
                    mapOf(
                        "libraryId" to "lib-sample",
                        "title" to "Sample \"work\"",
                        "sourceId" to "sample.source",
                        "link" to link("/manga/sample.source/lib-sample"),
                        "categories" to listOf("Sample"),
                    ),
            )
        when (event) {
            WebhookEvent.CHAPTERS_DISCOVERED -> {
                base["chapters"] =
                    listOf(mapOf("id" to "c-51", "name" to "Chapter 51", "number" to "51", "link" to link("/read/sample.source/42/c-51")))
                base["count"] = 1
            }

            WebhookEvent.DOWNLOAD_STARTED,
            WebhookEvent.DOWNLOAD_FINISHED,
            WebhookEvent.DOWNLOAD_COMPLETED_IN_MY_LIBRARY,
            WebhookEvent.NEW_CHAPTER_DOWNLOADED,
            -> {
                base["download"] =
                    mapOf(
                        "id" to "job-sample",
                        "status" to if (event == WebhookEvent.DOWNLOAD_STARTED) "FETCHING_PAGES" else "COMPLETED",
                        "chapterName" to "Chapter 51",
                        "chapterNumber" to "51",
                        "origin" to "AUTOMATIC",
                        "error" to null,
                        "link" to link("/read/sample.source/42/c-51"),
                    )
            }

            WebhookEvent.INTERVENTION_REQUIRED -> {
                base.remove("work")
                base["trigger"] = "source"
                base["intervention"] =
                    mapOf(
                        "id" to "intervention-sample",
                        "sourceId" to "sample.source",
                        "reason" to "READER_VERIFICATION_REQUIRED",
                        "link" to link("/interventions/intervention-sample"),
                    )
            }
        }
        return base
    }

    private fun work(entry: LibraryEntry): Map<String, Any?> {
        val names = categories.categories().associate { it.id to it.name }
        return mapOf(
            "libraryId" to entry.libraryId,
            "title" to entry.snapshot.details.manga.title,
            "sourceId" to entry.canonicalSourceId,
            "link" to link("/manga/${seg(entry.canonicalSourceId)}/${seg(entry.libraryId)}"),
            "categories" to categories.categoriesOf(entry.libraryId).mapNotNull(names::get).sorted(),
        )
    }

    private fun link(path: String) = publicBase.trimEnd('/') + path

    private fun seg(value: String) = URLEncoder.encode(value, StandardCharsets.UTF_8).replace("+", "%20")
}
