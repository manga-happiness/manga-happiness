package app.mangahappiness.application

import app.mangahappiness.application.models.LocalWorkCandidate
import app.mangahappiness.application.models.LocalWorkInput
import app.mangahappiness.application.models.RuntimeChallengeSolver
import app.mangahappiness.application.models.RuntimeCompatibility
import app.mangahappiness.application.models.RuntimeCompatibilityState
import app.mangahappiness.application.models.RuntimeState
import app.mangahappiness.application.models.SourceIdentity
import app.mangahappiness.application.models.SourceImage
import app.mangahappiness.application.models.SourceWork
import app.mangahappiness.application.models.UpstreamWorkCandidate
import app.mangahappiness.application.models.UpstreamWorkInput
import app.mangahappiness.domain.models.catalog.Chapter
import app.mangahappiness.domain.models.catalog.MangaDetails
import app.mangahappiness.domain.models.catalog.MangaPage
import app.mangahappiness.domain.models.source.SourceDescriptor
import app.mangahappiness.domain.models.source.SourceFilter
import app.mangahappiness.domain.models.source.SourcePage
import app.mangahappiness.domain.models.source.SourcePreference
import app.mangahappiness.domain.models.source.SourceReference
import app.mangahappiness.domain.models.source.session.SourceSession

class SourceFailure(
    val code: String,
    val retryable: Boolean = false,
    val work: SourceWork? = null,
    val httpStatus: Int? = null,
    /**
     * For `SERVER_BLOCKED`, when the source's pause of verifications ends; for `SOURCE_LIMITED`, when the site accepts
     * another attempt (epoch milliseconds).
     */
    val pausedUntil: Long? = work?.pausedUntil,
) : RuntimeException("Source operation failed: $code")

/** The port exchanges normalized models and opaque references, never wire/library/parser types. */

interface SourceRuntime {
    fun sources(): List<SourceDescriptor>

    /**
     * Converts backup identities through the source's `upstreamIdentity` (`toLocal`), at most 500
     * works. An `offline` source answers at once without network; an `online` one runs as a
     * background operation with its session and interventions, under [operationId] so a retry
     * after a restart reuses it. Fails with `UNSUPPORTED_CAPABILITY` for a source without it.
     * [upstreamSourceId] is the Tachiyomi/Mihon source ID of the backup works, primary or accepted;
     * a runtime that cannot pass it to the source leaves it out.
     */
    fun toLocal(
        sourceId: String,
        mode: String,
        works: List<UpstreamWorkInput>,
        operationId: String,
        upstreamSourceId: String? = null,
    ): List<LocalWorkCandidate> = throw SourceFailure("UNSUPPORTED_CAPABILITY")

    /** The inverse conversion (`toUpstream`), with the same modes and limits as [toLocal]. */
    fun toUpstream(
        sourceId: String,
        mode: String,
        works: List<LocalWorkInput>,
        operationId: String,
    ): List<UpstreamWorkCandidate> = throw SourceFailure("UNSUPPORTED_CAPABILITY")

    fun search(
        sourceId: String,
        page: Int,
        query: String,
        filters: Map<String, Any?>,
    ): MangaPage

    fun search(
        sourceId: String,
        page: Int,
        query: String,
        filters: Map<String, Any?>,
        operationId: String,
    ): MangaPage = search(sourceId, page, query, filters)

    fun details(reference: SourceReference): MangaDetails

    fun updateDetails(
        previous: MangaDetails,
        fetchDetails: Boolean,
        fetchChapters: Boolean,
    ): MangaDetails = throw SourceFailure("PARTIAL_UPDATE_UNSUPPORTED")

    fun filters(sourceId: String): List<SourceFilter>

    fun preferences(sourceId: String): List<SourcePreference>

    fun savePreferences(
        sourceId: String,
        values: Map<String, Any?>,
    ): Map<String, Any?>

    fun configure(
        sessionId: String,
        expectedGeneration: Long,
        identity: SourceIdentity,
    ): SourceSession

    fun state(): RuntimeState

    fun retrySession(
        sessionId: String,
        expectedGeneration: Long,
    ): SourceSession = throw SourceFailure("RETRY_UNSUPPORTED")

    /**
     * Retries the session of [sourceId] like [retrySession] when the running generation has not
     * opened it yet (a restart restores a session left in an intervention as `BROWSER_LOST`).
     * Starts the runner. Answers the session after the retry.
     */
    fun retrySource(sourceId: String): SourceSession = throw SourceFailure("RETRY_UNSUPPORTED")

    fun beginPages(
        chapter: Chapter,
        operationId: String,
    ): SourceWork

    fun beginPages(
        chapter: Chapter,
        operationId: String,
        sourceRevision: String?,
    ): SourceWork = beginPages(chapter, operationId)

    fun beginImage(
        page: SourcePage,
        operationId: String,
        sessionId: String?,
        generation: Long?,
    ): SourceWork

    fun beginImage(
        page: SourcePage,
        operationId: String,
        sessionId: String?,
        generation: Long?,
        sourceRevision: String?,
    ): SourceWork = beginImage(page, operationId, sessionId, generation)

    /**
     * Page list for the reader: the same `getPageList` operation with the `interactive` wait class,
     * bounded by the deadline of an operation a user waits for on screen.
     */
    fun beginReaderPages(
        chapter: Chapter,
        operationId: String,
        sourceRevision: String?,
    ): SourceWork = beginPages(chapter, operationId, sourceRevision)

    /** One image for the reader: the same `getImage` operation with the `interactive` wait class. */
    fun beginReaderImage(
        page: SourcePage,
        operationId: String,
        sourceRevision: String?,
    ): SourceWork = beginImage(page, operationId, null, null, sourceRevision)

    fun work(operationId: String): SourceWork

    fun pages(operationId: String): List<SourcePage>

    fun image(operationId: String): SourceImage

    fun cover(reference: SourceReference): SourceImage = throw SourceFailure("COVER_NOT_FOUND")

    /** The image of [chapter]'s thumbnail, obtained through the source (`THUMBNAIL_UNAVAILABLE` without one). */
    fun chapterThumbnail(chapter: Chapter): SourceImage = throw SourceFailure("THUMBNAIL_UNAVAILABLE")

    fun cancel(operationId: String)

    fun cancelIntervention(id: String): Unit = throw BrowserAccessFailure("INTERVENTION_CANCEL_UNAVAILABLE")

    /** Whether the connected runner is the version this application expects. */
    fun compatibility(): RuntimeCompatibility = RuntimeCompatibility(RuntimeCompatibilityState.COMPATIBLE)

    /** Challenge-solver limit currently applied by the runner. */
    fun challengeSolver(): RuntimeChallengeSolver = throw SourceFailure("CHALLENGE_SOLVER_UNSUPPORTED")

    fun configureChallengeSolver(maxConcurrent: Int): RuntimeChallengeSolver = throw SourceFailure("CHALLENGE_SOLVER_UNSUPPORTED")
}
