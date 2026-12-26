package app.mangahappiness.infrastructure.runtime

import app.mangahappiness.application.BrowserAccessFailure
import app.mangahappiness.application.SourceFailure
import app.mangahappiness.application.SourceRuntime
import app.mangahappiness.application.models.LocalChapterCandidate
import app.mangahappiness.application.models.LocalWorkCandidate
import app.mangahappiness.application.models.LocalWorkInput
import app.mangahappiness.application.models.LogFields
import app.mangahappiness.application.models.RuntimeChallengeSolver
import app.mangahappiness.application.models.RuntimeCompatibility
import app.mangahappiness.application.models.RuntimeCompatibilityState
import app.mangahappiness.application.models.RuntimeState
import app.mangahappiness.application.models.SourceIdentity
import app.mangahappiness.application.models.SourceImage
import app.mangahappiness.application.models.SourceWork
import app.mangahappiness.application.models.SourceWorkState
import app.mangahappiness.application.models.UpstreamWorkCandidate
import app.mangahappiness.application.models.UpstreamWorkInput
import app.mangahappiness.domain.models.catalog.Chapter
import app.mangahappiness.domain.models.catalog.Manga
import app.mangahappiness.domain.models.catalog.MangaDetails
import app.mangahappiness.domain.models.catalog.MangaPage
import app.mangahappiness.domain.models.source.Choice
import app.mangahappiness.domain.models.source.SourceDescriptor
import app.mangahappiness.domain.models.source.SourceFilter
import app.mangahappiness.domain.models.source.SourcePage
import app.mangahappiness.domain.models.source.SourcePreference
import app.mangahappiness.domain.models.source.SourceReference
import app.mangahappiness.domain.models.source.lifecycle.RuntimeSourceInstallation
import app.mangahappiness.domain.models.source.session.Intervention
import app.mangahappiness.domain.models.source.session.SolverPageDelivery
import app.mangahappiness.domain.models.source.session.SourceSession
import app.mangahappiness.domain.models.source.session.UserAgentOrigin
import app.mangahappiness.domain.services.ChapterCommentsBusinessService
import app.mangahappiness.domain.services.WorkTitleBusinessService
import app.mangahappiness.infrastructure.json.JsonValues
import app.mangahappiness.infrastructure.logging.MdcWorkLog
import app.mangahappiness.infrastructure.runtime.client.RunnerClient
import app.mangahappiness.infrastructure.runtime.client.RunnerWait
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import org.slf4j.LoggerFactory
import java.io.IOException
import java.time.Duration
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference

/** Deadline of an operation a user waits for on screen, longer than the solver's own timeout. */
internal val INTERACTIVE_TIMEOUT: Duration = Duration.ofSeconds(90)

/** Margin for the runner to publish the expiry before the backend stops waiting. */
private val WAIT_GRACE: Duration = Duration.ofSeconds(2)

/** The runner's maximum operation timeout; an online identity conversion keeps waiting until it. */
private val BACKGROUND_IDENTITY_TIMEOUT: Duration = Duration.ofMinutes(5)

private val COVER_TIMEOUT: Duration = Duration.ofSeconds(30)

private const val MAX_IDENTITY_WORKS = 500

/** States in which an operation still runs in the runner. */
private val ACTIVE_STATES = setOf("RUNNING", "STREAMING")
private val ACTIVE_IDENTITY_STATES = setOf("RUNNING", "WAITING_FOR_HUMAN")

/**
 * Decodes the stable SDK/wire envelope only; source-specific metadata is never interpreted. The
 * installed source list comes from the effective durable installations ([installed]), never from
 * the runner; operations go through the channel client, which starts the runner on demand.
 */
class RuntimeSourceAdapter(
    private val client: RunnerClient,
    private val installed: () -> List<RuntimeSourceInstallation>,
    private val compatibility: () -> RuntimeCompatibility = { RuntimeCompatibility(RuntimeCompatibilityState.COMPATIBLE) },
    private val interactiveTimeout: Duration = INTERACTIVE_TIMEOUT,
    /** Applies a saved challenge-solver limit to the backend's solver queue at once. */
    private val solverLimitChanged: (Int) -> Unit = {},
    /** The User-Agent sessions share with the challenge browser, when known. */
    private val sharedUserAgent: () -> String? = { null },
) : SourceRuntime {
    /** Challenge-solver limit last applied to the backend's solver queue (the runner never receives it). */
    private val solverLimit = AtomicReference<RuntimeChallengeSolver?>(null)

    override fun sources(): List<SourceDescriptor> =
        guarded {
            installed().filter { it.compatible }.map { it.descriptor.copy(sourceRevision = it.revision) }
        }

    override fun search(
        sourceId: String,
        page: Int,
        query: String,
        filters: Map<String, Any?>,
    ): MangaPage = search(sourceId, page, query, filters, UUID.randomUUID().toString())

    override fun search(
        sourceId: String,
        page: Int,
        query: String,
        filters: Map<String, Any?>,
        operationId: String,
    ): MangaPage =
        guarded {
            val result =
                discovery(
                    sourceId,
                    "getSearchManga",
                    mapOf("page" to page, "query" to query, "filters" to filters),
                    operationId = operationId,
                )
            MangaPage(items(result.path("items")).map(::manga), int(result.path("page")), flag(result.path("hasNextPage")))
        }

    override fun details(reference: SourceReference): MangaDetails =
        updateDetails(MangaDetails(Manga(reference, ""), emptyList()), true, true)

    override fun updateDetails(
        previous: MangaDetails,
        fetchDetails: Boolean,
        fetchChapters: Boolean,
    ): MangaDetails =
        guarded {
            require(fetchDetails || fetchChapters)
            val reference = previous.manga.reference
            val revision = currentRevision(reference.sourceId)
            val result =
                discovery(
                    reference.sourceId,
                    "getMangaUpdate",
                    buildMap {
                        put("manga", node(reference))
                        if (previous.chapters.isNotEmpty()) put("chapters", previous.chapters.map { node(it.reference) })
                        put("fetchDetails", fetchDetails)
                        put("fetchChapters", fetchChapters)
                    },
                    revision,
                )
            MangaDetails(
                if (fetchDetails) manga(result.path("manga")) else previous.manga,
                if (fetchChapters) {
                    chapterList(result.path("chapters"), reference)
                } else {
                    previous.chapters
                },
                revision,
            )
        }

    private fun chapterList(
        value: JsonElement?,
        work: SourceReference,
    ): List<Chapter> =
        log.within(mapOf("source" to work.sourceId)) {
            val workId = work.id.takeIf(LogFields::isContextValue) ?: "[omitted]"
            val chapters =
                try {
                    items(value).map { chapter ->
                        Chapter(
                            reference(chapter),
                            text(chapter, "mangaId"),
                            text(chapter, "name", false),
                            optional(chapter, "number"),
                            optional(chapter, "uploadedAt"),
                            ChapterCommentsBusinessService.publicUrl(optional(chapter, "commentsUrl")),
                            ChapterCommentsBusinessService.publicUrl(optional(chapter, "thumbnailUrl")),
                        )
                    }
                } catch (error: SourceFailure) {
                    log.warn("Invalid chapter list for work $workId: ${error.code}")
                    throw SourceFailure("INVALID_CHAPTER_LIST")
                }
            if (chapters.any { it.reference.sourceId != work.sourceId || it.mangaId != work.id }) {
                log.warn("Invalid chapter list for work $workId: chapter belongs to another source or work")
                throw SourceFailure("INVALID_CHAPTER_LIST")
            }
            val unique = chapters.distinctBy { it.reference.id }
            val duplicates = chapters.size - unique.size
            if (duplicates > 0) {
                log.warn("Ignored $duplicates duplicate chapter entries for work $workId (${unique.size} unique chapters)")
            }
            unique
        }

    override fun filters(sourceId: String): List<SourceFilter> =
        guarded {
            if (sources().firstOrNull { it.id == sourceId }?.capabilities?.get("filters") != true) return@guarded emptyList()
            items(discovery(sourceId, "getFilters", emptyMap<String, Any>())).map { definition ->
                SourceFilter(
                    text(definition, "id"),
                    text(definition, "label"),
                    text(definition, "type"),
                    native(definition.path("defaultValue")),
                    choices(definition),
                    flag(definition.path("dynamic")),
                )
            }
        }

    override fun preferences(sourceId: String): List<SourcePreference> =
        guarded {
            val revision = requiredRevision(sourceId)
            val data =
                client.request(
                    "preferences",
                    buildJsonObject {
                        put("sourceId", sourceId)
                        put("revision", revision)
                    },
                    sourceId to revision,
                )
            items(data.path("definitions")).map { definition ->
                SourcePreference(
                    text(definition, "id"),
                    text(definition, "label"),
                    text(definition, "type"),
                    native(definition.path("defaultValue")),
                    optional(definition, "description"),
                    choices(definition),
                )
            }
        }

    override fun savePreferences(
        sourceId: String,
        values: Map<String, Any?>,
    ): Map<String, Any?> =
        guarded {
            val revision = requiredRevision(sourceId)
            val data =
                client.request(
                    "save-preferences",
                    buildJsonObject {
                        put("sourceId", sourceId)
                        put("revision", revision)
                        put("values", JsonValues.element(values))
                    },
                    sourceId to revision,
                )
            (data.path("values") as? JsonObject ?: throw SourceFailure("INVALID_RESPONSE")).mapValues { native(it.value) }
        }

    override fun configure(
        sessionId: String,
        expectedGeneration: Long,
        identity: SourceIdentity,
    ): SourceSession =
        guarded {
            val own = identity.userAgent?.trim()?.ifEmpty { null }
            // A session of its own keeps its User-Agent (`fixed`); one that shares follows the runner's shared copy.
            val userAgent = own ?: sharedUserAgent() ?: throw SourceFailure("RUNTIME_UNAVAILABLE", true)
            val values = mapOf("userAgent" to userAgent, "policy" to if (own != null) "fixed" else "allow-joint-update")
            session(
                client.request(
                    "configure-session",
                    buildJsonObject {
                        put("sessionId", sessionId)
                        put("expectedGeneration", expectedGeneration)
                        put("identity", JsonValues.element(values))
                        put("cookies", JsonValues.element(identity.cookies.map { mapOf("url" to it.url, "cookie" to it.cookie) }))
                    },
                ),
            )
        }

    override fun retrySession(
        sessionId: String,
        expectedGeneration: Long,
    ): SourceSession =
        guarded {
            session(
                client.request(
                    "retry-session",
                    buildJsonObject {
                        put("sessionId", sessionId)
                        put("expectedGeneration", expectedGeneration)
                    },
                ),
            )
        }

    override fun retrySource(sourceId: String): SourceSession =
        guarded {
            val revision = requiredRevision(sourceId)
            session(
                client.request(
                    "retry-source",
                    buildJsonObject {
                        put("sourceId", sourceId)
                        put("revision", revision)
                    },
                    revision = sourceId to revision,
                ),
            )
        }

    /** Sessions and interventions of the running generation; a stopped runner has none. */
    override fun state(): RuntimeState =
        guarded {
            val running = client.running() ?: return@guarded RuntimeState(emptyList(), emptyList())
            RuntimeState(
                running.sessions().map(::session),
                running.interventions().map { value ->
                    Intervention(
                        text(value, "id"),
                        text(value, "sessionId"),
                        text(value, "sourceId"),
                        text(value, "state"),
                        text(value, "reason"),
                        items(value.path("operationIds")).map(::scalar),
                        long(value.path("revision")),
                        long(value.path("updatedAt")),
                        flag(value.path("browserAvailable")),
                        optional(value, "sourceRevision"),
                        integral(value.path("expiresAt")),
                        optional(value, "endReason"),
                    )
                },
            )
        }

    override fun beginPages(
        chapter: Chapter,
        operationId: String,
    ): SourceWork = beginPages(chapter, operationId, currentRevision(chapter.reference.sourceId))

    override fun beginPages(
        chapter: Chapter,
        operationId: String,
        sourceRevision: String?,
    ): SourceWork =
        begin(
            operationId,
            chapter.reference.sourceId,
            sourceRevision,
            "getPageList",
            mapOf("chapter" to node(chapter.reference)),
            RunnerWait.BACKGROUND,
        )

    override fun beginImage(
        page: SourcePage,
        operationId: String,
        sessionId: String?,
        generation: Long?,
    ): SourceWork = beginImage(page, operationId, sessionId, generation, currentRevision(page.reference.sourceId))

    override fun beginImage(
        page: SourcePage,
        operationId: String,
        sessionId: String?,
        generation: Long?,
        sourceRevision: String?,
    ): SourceWork =
        begin(
            operationId,
            page.reference.sourceId,
            sourceRevision,
            "getImage",
            mapOf("page" to node(page.reference)),
            RunnerWait.BACKGROUND,
            sessionId = sessionId,
            generation = generation,
        )

    override fun beginReaderPages(
        chapter: Chapter,
        operationId: String,
        sourceRevision: String?,
    ): SourceWork =
        begin(
            operationId,
            chapter.reference.sourceId,
            sourceRevision,
            "getPageList",
            mapOf("chapter" to node(chapter.reference)),
            RunnerWait.INTERACTIVE,
            interactiveTimeout,
        )

    override fun beginReaderImage(
        page: SourcePage,
        operationId: String,
        sourceRevision: String?,
    ): SourceWork =
        begin(
            operationId,
            page.reference.sourceId,
            sourceRevision,
            "getImage",
            mapOf("page" to node(page.reference)),
            RunnerWait.INTERACTIVE,
            interactiveTimeout,
        )

    override fun work(operationId: String): SourceWork =
        guarded {
            client.operation(operationId)?.let(::work)
                ?: SourceWork(operationId, SourceWorkState.LOST, "", 0, errorCode = "OPERATION_NOT_FOUND")
        }

    override fun pages(operationId: String): List<SourcePage> =
        guarded {
            val operation = client.operation(operationId) ?: throw SourceFailure("OPERATION_NOT_FOUND")
            if (text(operation, "state") != "SUCCEEDED" || text(operation, "method") != "getPageList") {
                throw SourceFailure("OPERATION_PENDING", true, work(operation))
            }
            val pages =
                items(operation["result"] ?: throw SourceFailure("INVALID_RESPONSE")).map { value ->
                    val index = integral(value.path("index"))
                    if (index == null || index !in 0..Int.MAX_VALUE) throw SourceFailure("INVALID_RESPONSE")
                    SourcePage(reference(value), text(value, "chapterId"), index.toInt())
                }
            if (pages.isEmpty() || pages.map { it.index } != pages.indices.toList() ||
                pages.map { it.reference.id }.distinct().size != pages.size
            ) {
                throw SourceFailure("INVALID_RESPONSE")
            }
            pages
        }

    override fun image(operationId: String): SourceImage = guarded { client.image(operationId) }

    override fun cover(reference: SourceReference): SourceImage =
        guarded {
            val id = UUID.randomUUID().toString()
            try {
                client.submit(
                    id,
                    reference.sourceId,
                    requiredRevision(reference.sourceId),
                    "getCover",
                    JsonValues.element(mapOf("manga" to node(reference))),
                    RunnerWait.INTERACTIVE,
                    COVER_TIMEOUT,
                )
                val operation = client.await(id, COVER_TIMEOUT + WAIT_GRACE) { it.state() != "RUNNING" }
                when (operation?.state()) {
                    "STREAMING", "STREAMED" -> {
                        client.image(id)
                    }

                    null, "RUNNING" -> {
                        throw SourceFailure("TIMEOUT", true)
                    }

                    else -> {
                        val current = work(operation)
                        throw SourceFailure(current.errorCode ?: "COVER_UNAVAILABLE", current.retryable, current)
                    }
                }
            } catch (error: Exception) {
                runCatching { client.cancel(id) }
                throw error
            }
        }

    /**
     * The thumbnail of [chapter], streamed by the runner as an image like a cover. A runner on a level
     * without thumbnails is never asked: the client refuses the method before sending anything.
     */
    override fun chapterThumbnail(chapter: Chapter): SourceImage =
        guarded {
            val id = UUID.randomUUID().toString()
            val sourceId = chapter.reference.sourceId
            try {
                client.submit(
                    id,
                    sourceId,
                    requiredRevision(sourceId),
                    "getChapterThumbnail",
                    JsonValues.element(mapOf("chapter" to node(chapter.reference))),
                    RunnerWait.INTERACTIVE,
                    COVER_TIMEOUT,
                )
                val operation = client.await(id, COVER_TIMEOUT + WAIT_GRACE) { it.state() != "RUNNING" }
                when (operation?.state()) {
                    "STREAMING", "STREAMED" -> {
                        client.image(id)
                    }

                    null, "RUNNING" -> {
                        throw SourceFailure("TIMEOUT", true)
                    }

                    else -> {
                        val current = work(operation)
                        throw SourceFailure(current.errorCode ?: "THUMBNAIL_UNAVAILABLE", current.retryable, current)
                    }
                }
            } catch (error: Exception) {
                runCatching { client.cancel(id) }
                throw error
            }
        }

    override fun cancel(operationId: String) {
        guarded { client.cancel(operationId) }
    }

    override fun cancelIntervention(id: String) {
        if (client.running()?.cancelIntervention(id) == false) throw BrowserAccessFailure("INTERVENTION_CANCEL_UNAVAILABLE")
    }

    override fun compatibility(): RuntimeCompatibility = compatibility.invoke()

    override fun challengeSolver(): RuntimeChallengeSolver = solverLimit.get() ?: RuntimeChallengeSolver(1, false)

    override fun configureChallengeSolver(maxConcurrent: Int): RuntimeChallengeSolver =
        RuntimeChallengeSolver(maxConcurrent, true).also {
            solverLimitChanged(maxConcurrent)
            solverLimit.set(it)
        }

    override fun toLocal(
        sourceId: String,
        mode: String,
        works: List<UpstreamWorkInput>,
        operationId: String,
        upstreamSourceId: String?,
    ): List<LocalWorkCandidate> =
        guarded {
            require(works.size <= MAX_IDENTITY_WORKS)
            val converted =
                mapOf(
                    "works" to
                        works.map { work ->
                            buildMap {
                                put("key", work.key)
                                put("url", work.url)
                                work.title?.takeIf { it.isNotBlank() }?.let { put("title", it) }
                                put(
                                    "chapters",
                                    work.chapters.map { chapter ->
                                        buildMap {
                                            put("url", chapter.url)
                                            chapter.name?.takeIf { it.isNotBlank() }?.let { put("name", it) }
                                            chapter.number?.takeIf { it.isNotBlank() }?.let { put("number", it) }
                                            chapter.scanlator?.takeIf { it.isNotBlank() }?.let { put("scanlator", it) }
                                        }
                                    },
                                )
                            }
                        },
                )
            val input =
                buildMap {
                    put("mode", mode)
                    put("direction", "toLocal")
                    if (upstreamSourceId != null) {
                        put("upstreamSourceId", upstreamSourceId)
                    }
                    putAll(converted)
                }
            val titles = works.associate { it.key to it.title }
            items(identity(sourceId, mode, input, operationId).path("works")).map { work ->
                val manga = work.path("manga") as? JsonObject
                // A reference good for `getMangaUpdate`: the contract requires a title, which the
                // source may leave out; the backup's title stands in until the details replace it.
                val title = optional(manga, "title") ?: titles[optional(work, "key")]?.takeIf { it.isNotBlank() } ?: optional(manga, "id")
                val reference =
                    manga?.takeIf { it["url"] is JsonPrimitive && it["metadata"] is JsonObject }?.let {
                        runCatching {
                            reference(JsonObject(it + ("sourceId" to JsonPrimitive(sourceId)) + ("title" to JsonPrimitive(title))))
                        }.getOrNull()
                    }
                LocalWorkCandidate(
                    text(work, "key"),
                    manga?.let { text(it, "id") },
                    items(work.path("chapters")).map { chapter ->
                        LocalChapterCandidate(
                            text(chapter, "url"),
                            (chapter.path("chapter") as? JsonObject)?.let { text(it, "id") },
                            optional(chapter, "number"),
                        )
                    },
                    reference,
                    manga?.let { optional(it, "title") },
                )
            }
        }

    override fun toUpstream(
        sourceId: String,
        mode: String,
        works: List<LocalWorkInput>,
        operationId: String,
    ): List<UpstreamWorkCandidate> =
        guarded {
            require(works.size <= MAX_IDENTITY_WORKS)
            val input =
                mapOf(
                    "mode" to mode,
                    "direction" to "toUpstream",
                    "works" to
                        works.map { work ->
                            mapOf(
                                "key" to work.key,
                                "manga" to node(work.manga),
                                "chapters" to work.chapters.map { node(it.reference) },
                            )
                        },
                )
            items(identity(sourceId, mode, input, operationId).path("works")).map { work ->
                UpstreamWorkCandidate(
                    text(work, "key"),
                    optional(work, "url"),
                    items(work.path("chapters")).associate { text(it, "id") to optional(it, "url") },
                )
            }
        }

    /**
     * Runs one `upstream-identity` operation. `offline` is a short interactive call; `online` is a
     * background operation that keeps waiting through interventions, and a known [operationId]
     * in the running generation returns the known operation instead of running it again.
     */
    private fun identity(
        sourceId: String,
        mode: String,
        input: Map<String, Any>,
        operationId: String,
    ): JsonElement {
        if (mode !in SourceDescriptor.UPSTREAM_IDENTITY_MODES) throw SourceFailure("UNSUPPORTED_CAPABILITY")
        val online = mode == "online"
        val timeout = if (online) BACKGROUND_IDENTITY_TIMEOUT else interactiveTimeout
        val operation =
            client.submitAndAwait(operationId, timeout + WAIT_GRACE, { it.state() !in ACTIVE_IDENTITY_STATES }) {
                client.submit(
                    operationId,
                    sourceId,
                    requiredRevision(sourceId),
                    "upstream-identity",
                    JsonValues.element(input),
                    if (online) RunnerWait.BACKGROUND else RunnerWait.INTERACTIVE,
                    timeout,
                )
            }
        if (operation == null || operation.state() in ACTIVE_IDENTITY_STATES) {
            runCatching { client.cancel(operationId) }
            throw SourceFailure("TIMEOUT", true)
        }
        if (operation.state() != "SUCCEEDED") {
            val error = operation["error"] as? JsonObject
            throw SourceFailure(
                optional(error, "code") ?: "SOURCE_FAILED",
                flag(error.path("retryable")),
                pausedUntil = integral(error.path("pausedUntil")),
            )
        }
        return operation["result"] ?: throw SourceFailure("INVALID_RESPONSE")
    }

    private fun begin(
        operationId: String,
        sourceId: String,
        sourceRevision: String?,
        method: String,
        input: Map<String, Any?>,
        wait: RunnerWait,
        timeout: Duration? = null,
        sessionId: String? = null,
        generation: Long? = null,
    ): SourceWork =
        guarded {
            client.submit(
                operationId,
                sourceId,
                sourceRevision ?: requiredRevision(sourceId),
                method,
                JsonValues.element(input),
                wait,
                timeout,
                sessionId,
                generation?.takeIf { it > 0 },
            )
            client.operation(operationId)?.let(::work)
                ?: SourceWork(operationId, SourceWorkState.RUNNING, sessionId.orEmpty(), generation ?: 0)
        }

    private fun discovery(
        sourceId: String,
        method: String,
        input: Any,
        sourceRevision: String? = currentRevision(sourceId),
        operationId: String = UUID.randomUUID().toString(),
    ): JsonElement {
        val id = operationId
        // One deadline for an interactive call: the runner bounds the operation (including a queued
        // challenge resolution) and the backend stops waiting at the same time.
        val operation =
            client.submitAndAwait(id, interactiveTimeout + WAIT_GRACE, { it.state() !in ACTIVE_STATES }) {
                client.submit(
                    id,
                    sourceId,
                    sourceRevision ?: throw SourceFailure("SOURCE_UNAVAILABLE"),
                    method,
                    JsonValues.element(input),
                    RunnerWait.INTERACTIVE,
                    interactiveTimeout,
                )
            }
        if (operation == null || operation.state() in ACTIVE_STATES) {
            runCatching { client.cancel(id) }
            throw SourceFailure("TIMEOUT", true, operation?.let(::work))
        }
        if (operation.state() != "SUCCEEDED") {
            val current = work(operation)
            throw SourceFailure(
                current.errorCode ?: if (current.state == SourceWorkState.WAITING) "INTERVENTION_REQUIRED" else "SOURCE_FAILED",
                current.retryable,
                current,
            )
        }
        return operation["result"] ?: throw SourceFailure("INVALID_RESPONSE")
    }

    private fun currentRevision(sourceId: String): String? = sources().firstOrNull { it.id == sourceId }?.sourceRevision

    private fun requiredRevision(sourceId: String): String = currentRevision(sourceId) ?: throw SourceFailure("SOURCE_UNAVAILABLE")

    private fun JsonObject.state(): String? = (this["state"] as? JsonPrimitive)?.content

    private fun work(value: JsonObject): SourceWork {
        val state =
            when (value.state()) {
                "RUNNING" -> SourceWorkState.RUNNING

                "WAITING_FOR_HUMAN" -> SourceWorkState.WAITING

                "SUCCEEDED" -> SourceWorkState.COMPLETE

                // Image bytes are held by the backend from the first chunk on: the stream is ready to read.
                "STREAMING", "STREAMED" -> SourceWorkState.IMAGE_READY

                "CANCELLED" -> SourceWorkState.CANCELLED

                else -> SourceWorkState.FAILED
            }
        val error = value["error"] as? JsonObject
        return SourceWork(
            text(value, "operationId"),
            state,
            optional(value, "sessionId").orEmpty(),
            integral(value["generation"]) ?: 0,
            optional(value, "interventionId"),
            optional(error, "code"),
            flag(error.path("retryable")),
            integral(error.path("pausedUntil")),
            integral(error.path("httpStatus"))?.toInt(),
        )
    }

    private fun manga(value: JsonElement?): Manga =
        Manga(
            reference(
                value,
            ),
            text(
                value,
                "title",
            ),
            optional(value, "coverUrl"),
            optional(value, "description"),
            if (value.path("genres") is JsonArray) {
                items(value.path("genres")).map(::scalar)
            } else {
                emptyList()
            },
            optional(value, "status"),
            if (value.path("alternateTitles") is JsonArray) {
                WorkTitleBusinessService.informed(items(value.path("alternateTitles")).map(::scalar))
            } else {
                emptyList()
            },
        )

    private fun session(value: JsonElement?): SourceSession =
        SourceSession(
            text(value, "id"),
            text(value, "sourceId"),
            long(value.path("generation")),
            long(value.path("revision")),
            text(value, "status"),
            optional(value, "sourceRevision"),
            flag(value.path("ownUserAgent")),
            optional(value, "userAgentOrigin")?.let(UserAgentOrigin::valueOf),
            value.path("pageDelivery")?.let { SolverPageDelivery(text(it.path("solver"), "name"), long(it.path("until"))) },
        )

    /** The choices of a filter or preference; a source may leave the name of its "no selection" choice blank. */
    private fun choices(value: JsonElement?): List<Choice> =
        if (value.path("choices") is JsonArray) {
            items(value.path("choices")).map {
                Choice(text(it, "value", false), text(it, "label", false))
            }
        } else {
            emptyList()
        }

    private fun reference(value: JsonElement?): SourceReference {
        if (value.path("metadata") !is JsonObject) throw SourceFailure("INVALID_REFERENCE")
        text(value, "url")
        return SourceReference(text(value, "sourceId"), text(value, "id"), value.toString(), text(value, "url"))
    }

    private fun node(reference: SourceReference): JsonElement {
        val value =
            try {
                JsonValues.parse(reference.json)
            } catch (_: RuntimeException) {
                throw SourceFailure("INVALID_REFERENCE")
            }
        val normalized = reference(value)
        if (normalized.id != reference.id || normalized.sourceId != reference.sourceId) throw SourceFailure("INVALID_REFERENCE")
        return value
    }

    /** The field [key] of an object, or null when missing (or [this] is not an object). */
    private fun JsonElement?.path(key: String): JsonElement? = (this as? JsonObject)?.get(key)

    private fun text(
        value: JsonElement?,
        key: String,
        nonEmpty: Boolean = true,
    ): String {
        val field = value.path(key) as? JsonPrimitive
        if (field == null || !field.isString || (nonEmpty && field.content.isBlank())) throw SourceFailure("INVALID_RESPONSE")
        return field.content
    }

    private fun optional(
        value: JsonElement?,
        key: String,
    ): String? =
        value.path(key).let {
            if (it == null || it is JsonNull) null else text(value, key, false)
        }

    private fun items(value: JsonElement?): List<JsonElement> = value as? JsonArray ?: throw SourceFailure("INVALID_RESPONSE")

    /** A scalar as text, as the wire states it. */
    private fun scalar(value: JsonElement): String =
        (value as? JsonPrimitive)?.takeUnless { it is JsonNull }?.content ?: throw SourceFailure("INVALID_RESPONSE")

    /** A boolean flag; a missing or null field is false. */
    private fun flag(value: JsonElement?): Boolean = (value as? JsonPrimitive)?.booleanOrNull ?: false

    /** An integral JSON number, or null when the value is not one. */
    private fun integral(value: JsonElement?): Long? = (value as? JsonPrimitive)?.takeUnless { it.isString }?.longOrNull

    /** A long number; a missing or null field is zero. */
    private fun long(value: JsonElement?): Long =
        when (value) {
            null, JsonNull -> 0
            else -> integral(value) ?: throw SourceFailure("INVALID_RESPONSE")
        }

    private fun int(value: JsonElement?): Int {
        val number = integral(value)
        if (number == null || number !in Int.MIN_VALUE..Int.MAX_VALUE) throw SourceFailure("INVALID_RESPONSE")
        return number.toInt()
    }

    private fun native(node: JsonElement?): Any? =
        when (node) {
            null, JsonNull -> {
                null
            }

            is JsonArray -> {
                node.map(::native)
            }

            is JsonObject -> {
                node.mapValues { native(it.value) }
            }

            is JsonPrimitive -> {
                when {
                    node.isString -> node.content
                    node.booleanOrNull != null -> node.booleanOrNull
                    node.longOrNull != null -> node.longOrNull
                    else -> node.doubleOrNull ?: throw SourceFailure("INVALID_RESPONSE")
                }
            }
        }

    private fun <T> guarded(block: () -> T): T =
        try {
            block()
        } catch (error: SourceFailure) {
            throw error
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            throw SourceFailure("CANCELLED")
        } catch (_: IOException) {
            throw SourceFailure("RUNTIME_UNAVAILABLE", true)
        }

    private companion object {
        val log = MdcWorkLog(LoggerFactory.getLogger(RuntimeSourceAdapter::class.java))
    }
}
