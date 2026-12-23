package app.mangahappiness.application.services

import app.mangahappiness.application.ReaderFailure
import app.mangahappiness.application.RunnerLeases
import app.mangahappiness.application.SourceFailure
import app.mangahappiness.application.SourceRuntime
import app.mangahappiness.application.models.OutputImage
import app.mangahappiness.application.models.ReaderChapter
import app.mangahappiness.application.models.ReaderChapterRef
import app.mangahappiness.application.models.ReaderImage
import app.mangahappiness.application.models.ReaderImageContent
import app.mangahappiness.application.models.ReaderOrigin
import app.mangahappiness.application.models.ReaderVerification
import app.mangahappiness.application.models.ReaderVisit
import app.mangahappiness.application.models.Reading
import app.mangahappiness.application.models.RealTimeImageSource
import app.mangahappiness.application.models.RunnerLeaseKind
import app.mangahappiness.application.models.ServedImageEncoding
import app.mangahappiness.application.models.SourceWork
import app.mangahappiness.application.models.SourceWorkState
import app.mangahappiness.application.repositories.CatalogRepository
import app.mangahappiness.application.repositories.LibraryRepository
import app.mangahappiness.application.stores.CatalogCacheSettingsStore
import app.mangahappiness.application.stores.ChapterOutputReader
import app.mangahappiness.application.stores.DownloadedChapterStore
import app.mangahappiness.application.stores.QueueStore
import app.mangahappiness.application.stores.ReadingStore
import app.mangahappiness.application.stores.RunnerSettingsStore
import app.mangahappiness.domain.models.catalog.CatalogSnapshot
import app.mangahappiness.domain.models.catalog.Chapter
import app.mangahappiness.domain.models.catalog.ChapterNumber
import app.mangahappiness.domain.models.catalog.MangaIdentity
import app.mangahappiness.domain.models.download.DownloadedChapter
import app.mangahappiness.domain.models.image.ImageConsumer
import app.mangahappiness.domain.models.image.ImageOrigin
import app.mangahappiness.domain.models.library.ChapterKeys
import app.mangahappiness.domain.models.library.LibraryEntry
import app.mangahappiness.domain.models.progress.ChapterIdentity
import app.mangahappiness.domain.models.runner.RunnerSettings
import app.mangahappiness.domain.models.user.UserRole
import app.mangahappiness.domain.services.ChapterCommentsBusinessService
import app.mangahappiness.domain.services.ChapterKeyBusinessService
import app.mangahappiness.domain.services.ChapterVariantBusinessService
import app.mangahappiness.domain.services.DownloadedChapterBusinessService
import app.mangahappiness.domain.services.ReaderChapterOrderBusinessService
import java.io.BufferedInputStream
import java.io.FilterInputStream
import java.io.InputStream
import java.security.MessageDigest
import java.security.SecureRandom
import java.time.Duration
import java.util.HexFormat
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicReference

/**
 * Opens chapters for the reader by chapter identity, never by download job. The output of the
 * chapter's downloaded chapter is preferred while it validates (in a library work, the one with its
 * chapter key, previous versions included); otherwise the chapter is read
 * online through the installed source with interactive runner operations, which never create a
 * download job or keep images. A human verification met on the way is exposed only by id, state and
 * expiry, and the request it interrupted continues with the same operation once asked again.
 *
 * An online image the reader gives up on is cancelled in the runner, also before it is ready: by
 * [abandonImage], or by interrupting the thread that waits for it. Work paused for an intervention
 * follows the intervention's deadline even if the reader leaves.
 *
 * Images are served through [conversion] for the web reader ([ImageConsumer.WEB_READER]): the
 * image list of a downloaded chapter announces the type each image is served in, the reading id of
 * a downloaded chapter changes with the effective rule (so a browser never reuses an image cached
 * under another encoding), and an online image is converted only after it was checked not to be a
 * challenge page. Its conversion stops when the reader leaves, by interruption or [abandonImage].
 */
class ReaderService(
    private val queue: QueueStore,
    private val downloads: DownloadedChapterStore,
    private val outputs: ChapterOutputReader,
    private val readings: ReadingStore,
    private val sources: SourceService,
    private val runtime: SourceRuntime,
    private val library: LibraryRepository,
    private val cacheSettings: CatalogCacheSettingsStore,
    private val catalog: CatalogRepository? = null,
    private val newId: () -> String = ::token,
    private val sleep: (Long) -> Unit = Thread::sleep,
    private val nanoTime: () -> Long = System::nanoTime,
    private val waitTimeout: Duration = Duration.ofSeconds(95),
    private val leases: RunnerLeases = RunnerLeases.NONE,
    private val clock: () -> Long = System::currentTimeMillis,
    private val runnerSettings: RunnerSettingsStore? = null,
    private val opened: (Reading, Long) -> Unit = { _, _ -> },
    /** The real-time conversion; without it every image is served as stored. */
    private val conversion: RealTimeImageConversion? = null,
) {
    /** Per-process key that makes downloaded reading ids stable for a user, so browsers reuse cached images. */
    private val secret = ByteArray(32).also(SecureRandom()::nextBytes)

    /** Active runner operation IDs mapped to their page list or image key. */
    private val active = ConcurrentHashMap<String, String>()

    /** Online images being converted, by reading and image, so [abandonImage] can stop them. */
    private val converting = ConcurrentHashMap<String, Conversion>()

    /** The thread converting one online image; [abandoned] once [abandonImage] interrupted it. */
    private class Conversion(
        val thread: Thread,
    ) {
        var finished = false
        var abandoned = false
    }

    fun open(
        userId: String,
        sourceId: String,
        mangaId: String,
        chapterId: String,
        role: UserRole,
        visitId: String? = null,
    ): ReaderChapter {
        if (listOf(sourceId, mangaId, chapterId).any { it.isBlank() || it.length > MAX_ID }) {
            throw ReaderFailure(ReaderFailure.CHAPTER_UNAVAILABLE, "INVALID_CHAPTER")
        }
        val visit = visitId?.let { ReaderVisit(userId, it) }
        ensureVisitOpen(visit)
        val listing = listing(sourceId, mangaId, role)
        val binding = listing?.entry?.binding
        val downloaded = downloads.ofWork(listing?.libraryId, binding?.sourceId ?: sourceId, binding?.mangaId ?: mangaId)
        val listed =
            listing
                ?.snapshot
                ?.details
                ?.chapters
                ?.firstOrNull { it.reference.id == chapterId && it.reference.sourceId == sourceId }
        // A library work reads the variants of one chapter number as one chapter.
        val ordered =
            listing?.entry?.let { ChapterVariantBusinessService.collapsed(ChapterVariantBusinessService.groups(it, downloaded), chapterId) }
                ?: listing?.snapshot?.details?.chapters
        val (previous, next) = ordered?.let { ReaderChapterOrderBusinessService.neighbours(it, chapterId) } ?: (null to null)
        val unavailable = listing?.unavailable.orEmpty()
        val keys = listing?.keys ?: ChapterKeys.NONE
        val downloadOf = { identity: ChapterIdentity ->
            DownloadedChapterBusinessService.of(downloaded, keys, identity, listing?.libraryId)
        }
        val neighbours = { neighbour(previous, downloadOf, unavailable) to neighbour(next, downloadOf, unavailable) }
        // The link follows the requested chapter identity, even when its files came from another version.
        val comments = { current: Chapter? -> commentsUrl(current ?: listed, listing, sourceId, mangaId, chapterId) }

        // The downloaded chapter of the chapter key, which may hold a previous version. A variant without files
        // that cannot be read online either is read from the one download of its number.
        val download =
            downloadOf(ChapterIdentity(sourceId, mangaId, chapterId))
                ?: listed
                    ?.takeIf { chapterId in unavailable || !sources.readable(sourceId) }
                    ?.let(ChapterNumber::of)
                    ?.let { number -> listing.libraryId?.let { DownloadedChapterBusinessService.ofNumber(downloaded, it, number.text) } }
        val images = download?.let(outputs::images)
        if (download != null && images != null) {
            val reading =
                Reading(
                    downloadedId(userId, download.id),
                    userId,
                    sourceId,
                    mangaId,
                    chapterId,
                    ReaderOrigin.DOWNLOADED,
                    images.size,
                    download.id,
                )
            saveOpening(reading)
            val (before, after) = neighbours()
            return ReaderChapter(
                ReaderOrigin.DOWNLOADED,
                reading.id,
                ReaderChapterRef(sourceId, mangaId, chapterId, listed?.name ?: download.chapterName, listed?.number),
                listing
                    ?.snapshot
                    ?.details
                    ?.manga
                    ?.title ?: download.mangaTitle,
                listing?.libraryId,
                images.mapIndexed { index, image ->
                    // The type it is served in under the rule in force; the size stays the stored one.
                    val served = served(downloadedSource(download, index, image))
                    ReaderImage(index, image.sourcePage, image.part, image.width, image.height, served.contentType)
                },
                before,
                after,
                comments(null),
            )
        }

        if (listing != null && chapterId in listing.unavailable) {
            throw ReaderFailure(ReaderFailure.CHAPTER_UNAVAILABLE, "UNAVAILABLE_AT_SOURCE")
        }
        if (!sources.readable(sourceId)) throw ReaderFailure(ReaderFailure.CHAPTER_UNAVAILABLE, "SOURCE_UNAVAILABLE")
        // Online reading needs the runner: start it while the chapter is resolved.
        leases.prewarm()
        val jobs = queue.jobs()
        val chapter =
            listed ?: jobs
                .filter { it.sourceId == sourceId && it.mangaId == mangaId && it.chapterId == chapterId }
                .maxByOrNull { it.updatedAt }
                ?.let { Chapter(it.chapterReference, it.mangaId, it.chapterName) }
                ?: refreshed(sourceId, mangaId, chapterId, listing != null)
                ?: throw ReaderFailure(ReaderFailure.CHAPTER_UNAVAILABLE, "CATALOG_EXPIRED")
        val revision =
            try {
                sources.prepareReading(sourceId)
            } catch (failure: SourceFailure) {
                if (failure.code in UNREADABLE) throw ReaderFailure(ReaderFailure.CHAPTER_UNAVAILABLE, "SOURCE_UNAVAILABLE")
                throw failure
            }
        val pageKey =
            visit?.let { "${it.operationPrefix}pages:$sourceId:$mangaId:$chapterId" } ?: "pages:$userId:$sourceId:$mangaId:$chapterId"
        val work =
            await(userId, pageKey, setOf(SourceWorkState.COMPLETE), visit) { operation ->
                runtime.beginReaderPages(chapter, operation, revision)
            }
        val current = listing(sourceId, mangaId, role) ?: listing
        val pages = runtime.pages(work.id)
        val reading =
            Reading(
                newId(),
                userId,
                sourceId,
                mangaId,
                chapterId,
                ReaderOrigin.ONLINE,
                pages.size,
                pages = pages,
                sourceRevision = revision,
                visit = visit,
            )
        // A live reading keeps the runner up while its reader looks at the pages.
        leases.hold(RunnerLeaseKind.READING, reading.id, clock() + ttl())
        try {
            saveOpening(reading)
        } catch (failure: RuntimeException) {
            leases.release(RunnerLeaseKind.READING, reading.id)
            throw failure
        }
        val (before, after) = neighbours()
        return ReaderChapter(
            ReaderOrigin.ONLINE,
            reading.id,
            ReaderChapterRef(sourceId, mangaId, chapterId, chapter.name, chapter.number),
            current
                ?.snapshot
                ?.details
                ?.manga
                ?.title
                ?: jobs.firstOrNull { it.sourceId == sourceId && it.mangaId == mangaId }?.mangaTitle
                ?: sources.selectedManga(sourceId, mangaId)?.title
                ?: "",
            current?.libraryId,
            pages.mapIndexed { index, page -> ReaderImage(index, page.index, 1) },
            before,
            after,
            comments(chapter),
            onlineConcurrency =
                runnerSettings?.runnerSettings()?.onlineImagesPerReading ?: RunnerSettings.DEFAULT_ONLINE_IMAGES_PER_READING,
        )
    }

    fun image(
        userId: String,
        readingId: String,
        index: Int,
        role: UserRole,
    ): ReaderImageContent = checkNotNull(imageUnlessHeld(userId, readingId, index, role) { _, _ -> false })

    /**
     * Image [index] of a reading, served for the web reader: a downloaded image converted (or not) by
     * the rule in force, an online one fetched through the runner, checked not to be a challenge page
     * and then converted (or not). Null when [held] accepts the downloaded image's checksum and
     * encoding token: the client already holds those bytes, and nothing was converted. Throws
     * [InterruptedException] when the thread is interrupted while it waits or converts.
     */
    fun imageUnlessHeld(
        userId: String,
        readingId: String,
        index: Int,
        role: UserRole,
        held: (checksum: String, token: String) -> Boolean,
    ): ReaderImageContent? {
        val reading = readings.reading(readingId, userId, ttl()) ?: throw ReaderFailure(ReaderFailure.READING_EXPIRED)
        if (role == UserRole.READER) registeredWork(reading.sourceId, reading.mangaId, role)
        if (index !in 0 until reading.imageCount) throw ReaderFailure(ReaderFailure.IMAGE_NOT_FOUND)
        if (reading.origin == ReaderOrigin.DOWNLOADED) return downloadedImage(reading, index, held)
        val page = reading.pages[index]
        leases.hold(RunnerLeaseKind.READING, reading.id, clock() + ttl())
        ensureVisitOpen(reading.visit) { leases.release(RunnerLeaseKind.READING, reading.id) }
        val key = imageKey(reading, index)
        val work =
            await(userId, key, setOf(SourceWorkState.IMAGE_READY), reading.visit) { operation ->
                runtime.beginReaderImage(page, operation, reading.sourceRevision)
            }
        // Until its transfer ends, the image can still be abandoned.
        active[work.id] = key
        val release = { active.remove(work.id, key) }
        val cancel = {
            release()
            runCatching { runtime.cancel(work.id) }
        }
        val image =
            try {
                ensureVisitOpen(reading.visit)
                runtime.image(work.id)
            } catch (failure: Exception) {
                cancel()
                throw failure
            }
        val input = BufferedInputStream(image.input, PEEK)
        val type =
            image.contentType
                .substringBefore(';')
                .trim()
                .lowercase()
        if (!type.startsWith("image/") || looksLikeMarkup(input)) {
            cancel()
            input.close()
            throw ReaderFailure(ReaderFailure.INVALID_IMAGE)
        }
        val released =
            object : FilterInputStream(input) {
                override fun close() {
                    release()
                    super.close()
                }
            }
        val content = ReaderImageContent(type, image.contentLength, null, released) { cancel() }
        val conversion = conversion ?: return content
        // Only an image, never a challenge page, reaches the conversion, which closes or cancels it.
        return convert(key) {
            ensureVisitOpen(reading.visit) {
                content.cancel()
                content.close()
            }
            conversion.serve(ImageConsumer.WEB_READER, RealTimeImageSource.Online(content, "${reading.id}:$index"))
        }
    }

    /**
     * A downloaded image: opened and checked first, as when nothing converted (a changed output ends
     * the reading, also for an image the client holds), then announced and, unless [held], served by
     * the conversion, which reuses that first opening when it serves the image as stored.
     */
    private fun downloadedImage(
        reading: Reading,
        index: Int,
        held: (checksum: String, token: String) -> Boolean,
    ): ReaderImageContent? {
        // A removed or changed output ends the reading: the client asks again and reads online or learns why not.
        val download = reading.downloadId?.let(downloads::downloaded) ?: throw ReaderFailure(ReaderFailure.READING_EXPIRED)
        val first = AtomicReference(outputs.open(download, index) ?: throw ReaderFailure(ReaderFailure.READING_EXPIRED))
        try {
            val image = outputs.images(download)?.getOrNull(index) ?: throw ReaderFailure(ReaderFailure.READING_EXPIRED)
            val source =
                RealTimeImageSource.Downloaded(image) {
                    first.getAndSet(null) ?: outputs.open(download, index)
                }
            if (held(image.checksum, served(source).token)) return null
            val content = conversion?.serve(ImageConsumer.WEB_READER, source) ?: source.open()
            return content ?: throw ReaderFailure(ReaderFailure.READING_EXPIRED)
        } finally {
            first.getAndSet(null)?.close()
        }
    }

    /**
     * Runs the conversion of the online image [key] where [abandonImage] can stop it: an abandoned
     * conversion ends as a cancelled operation, with what it served closed.
     */
    private fun convert(
        key: String,
        serve: () -> ReaderImageContent?,
    ): ReaderImageContent {
        val entry = Conversion(Thread.currentThread())
        converting[key] = entry
        val result =
            try {
                runCatching { serve() }
            } finally {
                converting.remove(key, entry)
            }
        val abandoned =
            synchronized(entry) {
                entry.finished = true
                entry.abandoned
            }
        if (abandoned) {
            // The interruption was the abandonment's, not the request's.
            Thread.interrupted()
            result.getOrNull()?.close()
            throw SourceFailure("CANCELLED", true)
        }
        return checkNotNull(result.getOrThrow())
    }

    /**
     * The reader gave up on an online image: its runner operation is cancelled, ready or not. Only
     * the caller's own readings are affected; anything else, including an image that is not being
     * fetched, is ignored.
     */
    fun abandonImage(
        userId: String,
        readingId: String,
        index: Int,
    ) {
        val reading = readings.reading(readingId, userId, ttl()) ?: return
        if (reading.origin != ReaderOrigin.ONLINE) return
        val key = imageKey(reading, index)
        val pending = readings.pendingOperation(key)
        (active.filterValues { it == key }.keys + listOfNotNull(pending)).forEach { cancelUnlessVerifying(it, key) }
        // An image already transferred may still be converting: its conversion stops too.
        converting[key]?.let(::abandonConversion)
    }

    /** Closes the reading and cancels ordinary work; the interventions screen can still use the verification. */
    fun closeVisit(
        userId: String,
        visitId: String,
    ) {
        val visit = ReaderVisit(userId, visitId)
        val closed = readings.closeVisit(visit, maxOf(ttl(), waitTimeout.toMillis()))
        val operations = active.filterValues { it.startsWith(visit.operationPrefix) }.keys + closed.pendingOperations
        operations.forEach { cancelUnlessVerifying(it) }
        converting.forEach { (key, entry) ->
            if (key.startsWith(visit.operationPrefix)) abandonConversion(entry)
        }
        closed.readingIds.forEach { leases.release(RunnerLeaseKind.READING, it) }
    }

    private fun abandonConversion(entry: Conversion) {
        synchronized(entry) {
            if (!entry.finished) {
                entry.abandoned = true
                entry.thread.interrupt()
            }
        }
    }

    private fun ensureVisitOpen(
        visit: ReaderVisit?,
        cancel: () -> Unit = {},
    ) {
        if (visit != null && readings.visitClosed(visit)) {
            cancel()
            throw ReaderFailure(ReaderFailure.READING_EXPIRED)
        }
    }

    private fun cancelUnlessVerifying(
        operationId: String,
        key: String? = null,
    ) {
        // The runner can have entered its human phase since the last reader poll, including during a disconnect.
        val work = runCatching { runtime.work(operationId) }.getOrNull()
        if (work?.state == SourceWorkState.WAITING && work.interventionId != null) return
        if (key != null) readings.clearPendingOperation(key, operationId)
        runCatching { runtime.cancel(operationId) }
    }

    /** State and expiry of a verification met by one of the caller's readings. */
    fun verification(
        userId: String,
        verificationId: String,
    ): ReaderVerification {
        if (!readings.ownsVerification(userId, verificationId)) throw ReaderFailure(ReaderFailure.VERIFICATION_NOT_FOUND)
        return lookup(verificationId) ?: throw ReaderFailure(ReaderFailure.VERIFICATION_NOT_FOUND)
    }

    private fun lookup(id: String): ReaderVerification? {
        val live = runCatching { sources.refreshState() }.getOrNull()?.interventions?.firstOrNull { it.id == id }
        val known = live ?: queue.interventions().firstOrNull { it.id == id } ?: return null
        return ReaderVerification(known.id, known.state, live?.expiresAt ?: known.expiresAt, known.endReason)
    }

    /**
     * Runs one runner operation for a reader request, reusing the operation a verification left
     * pending under [key]. Waits until it reaches a [reusable] state; a verification keeps the
     * operation pending and answers `VERIFICATION_REQUIRED`.
     */
    private fun await(
        userId: String,
        key: String,
        reusable: Set<SourceWorkState>,
        visit: ReaderVisit?,
        start: (String) -> SourceWork,
    ): SourceWork {
        val pending =
            readings.pendingOperation(key)?.let { id ->
                runCatching { runtime.work(id) }.getOrNull()?.takeIf { it.state in reusable + ACTIVE }
            }
        val id = pending?.id ?: newId()
        val deadline = nanoTime() + waitTimeout.toNanos()
        active[id] = key
        try {
            ensureVisitOpen(visit)
            val work = pending ?: start(id)
            return poll(userId, key, reusable, work, deadline, visit)
        } catch (interrupted: InterruptedException) {
            // The request was abandoned while waiting: the operation is not needed anymore.
            cancelUnlessVerifying(id, key)
            throw interrupted
        } finally {
            active.remove(id, key)
        }
    }

    private fun poll(
        userId: String,
        key: String,
        reusable: Set<SourceWorkState>,
        started: SourceWork,
        deadline: Long,
        visit: ReaderVisit?,
    ): SourceWork {
        var work = started
        while (true) {
            ensureVisitOpen(visit) { cancelUnlessVerifying(work.id, key) }
            when (work.state) {
                SourceWorkState.RUNNING -> {
                    if (nanoTime() >= deadline) {
                        readings.clearPendingOperation(key, work.id)
                        runCatching { runtime.cancel(work.id) }
                        throw SourceFailure("TIMEOUT", true, work)
                    }
                    sleep(POLL_MILLIS)
                    work = runtime.work(work.id)
                }

                SourceWorkState.WAITING -> {
                    readings.savePendingOperation(key, work.id, ttl())
                    ensureVisitOpen(visit) { cancelUnlessVerifying(work.id, key) }
                    throw verificationRequired(userId, work)
                }

                in reusable -> {
                    readings.clearPendingOperation(key, work.id)
                    return work
                }

                else -> {
                    readings.clearPendingOperation(key, work.id)
                    throw SourceFailure(work.errorCode ?: "SOURCE_FAILED", work.retryable, work)
                }
            }
        }
    }

    private fun verificationRequired(
        userId: String,
        work: SourceWork,
    ): ReaderFailure {
        val id =
            work.interventionId
                ?: runCatching { sources.refreshState() }
                    .getOrNull()
                    ?.interventions
                    ?.firstOrNull { work.id in it.operationIds }
                    ?.id
                ?: return ReaderFailure(ReaderFailure.VERIFICATION_REQUIRED)
        readings.rememberVerification(userId, id, ttl())
        return ReaderFailure(
            ReaderFailure.VERIFICATION_REQUIRED,
            verification =
                lookup(id) ?: ReaderVerification(id, "WAITING_FOR_HUMAN", null),
        )
    }

    private class Listing(
        val snapshot: CatalogSnapshot,
        val libraryId: String?,
        /** Chapters of a library work that its source no longer lists. */
        val unavailable: Set<String> = emptySet(),
        /** The chapter keys of a library work's durable list. */
        val keys: ChapterKeys = ChapterKeys.NONE,
        val entry: LibraryEntry? = null,
    )

    /**
     * The work's chapter list: the library's durable list (also for detached works) without
     * superseded chapters, else the catalog kept in memory.
     */
    private fun listing(
        sourceId: String,
        mangaId: String,
        role: UserRole,
    ): Listing? {
        val entry = registeredWork(sourceId, mangaId, role)
        val snapshot = entry?.snapshot ?: sources.cachedDetails(sourceId, mangaId) ?: return null
        val unavailable =
            entry
                ?.chapters
                ?.filter { !it.availableAtSource }
                ?.mapTo(mutableSetOf()) { it.id }
                .orEmpty()
        return Listing(snapshot, entry?.libraryId, unavailable, ChapterKeyBusinessService.keys(entry?.chapters), entry)
    }

    private fun registeredWork(
        sourceId: String,
        mangaId: String,
        role: UserRole,
    ): LibraryEntry? {
        val identity = MangaIdentity(sourceId, mangaId)
        val entry =
            library.entry(identity) ?: library.resolve(sourceId, mangaId)?.takeIf {
                // A library ID alone can resolve a work page. Reader URLs identify a source work.
                role != UserRole.READER || it.libraryId != mangaId || it.identity == identity
            }
        if (entry == null && role == UserRole.READER) throw ReaderFailure(ReaderFailure.CHAPTER_UNAVAILABLE)
        return entry
    }

    /**
     * The validated comments link of a chapter: from the chapter opened, else the work's listed
     * chapters (library list included), else the stored catalog. Local data only; no source query.
     */
    private fun commentsUrl(
        chapter: Chapter?,
        listing: Listing?,
        sourceId: String,
        mangaId: String,
        chapterId: String,
    ): String? =
        sequenceOf(
            { chapter?.commentsUrl },
            {
                listing
                    ?.entry
                    ?.chapters
                    ?.firstOrNull { it.id == chapterId }
                    ?.chapter
                    ?.commentsUrl
            },
            { catalog?.chapter(sourceId, mangaId, chapterId)?.commentsUrl },
        ).firstNotNullOfOrNull { ChapterCommentsBusinessService.publicUrl(it()) }

    /** Loads the details again through the catalog when the work is still known; a stale list is refreshed. */
    private fun refreshed(
        sourceId: String,
        mangaId: String,
        chapterId: String,
        stale: Boolean,
    ): Chapter? {
        if (sources.selectedManga(sourceId, mangaId) == null) return null
        return sources
            .details(sourceId, mangaId, forceRefresh = stale)
            .details.chapters
            .firstOrNull { it.reference.id == chapterId }
    }

    private fun neighbour(
        chapter: Chapter?,
        downloadOf: (ChapterIdentity) -> DownloadedChapter?,
        unavailable: Set<String>,
    ): ReaderChapterRef? {
        chapter ?: return null
        val sourceId = chapter.reference.sourceId
        val downloaded = downloadOf(ChapterIdentity(sourceId, chapter.mangaId, chapter.reference.id)) != null
        val listed = chapter.reference.id !in unavailable
        val origin =
            when {
                downloaded -> ReaderOrigin.DOWNLOADED
                listed && sources.readable(sourceId) -> ReaderOrigin.ONLINE
                else -> null
            }
        return ReaderChapterRef(
            sourceId,
            chapter.mangaId,
            chapter.reference.id,
            chapter.name,
            chapter.number,
            origin,
            when {
                origin != null -> null
                !listed -> "UNAVAILABLE_AT_SOURCE"
                else -> "SOURCE_UNAVAILABLE"
            },
        )
    }

    /**
     * The reading id of a downloaded chapter: stable for a user and a downloaded chapter while the
     * effective rule for downloaded images stays, so browsers reuse cached images, and new once it
     * changes, so an image cached under another encoding is never reused. Without a converting rule
     * it is the id from before real-time conversions.
     */
    private fun downloadedId(
        userId: String,
        downloadId: String,
    ): String {
        val digest = MessageDigest.getInstance("SHA-256")
        digest.update(secret)
        digest.update("$userId\u0000$downloadId".toByteArray())
        val rule = conversion?.fingerprint(ImageConsumer.WEB_READER, ImageOrigin.DOWNLOADED).orEmpty()
        if (rule.isNotEmpty()) digest.update("\u0000$rule".toByteArray())
        return "d" + HexFormat.of().formatHex(digest.digest())
    }

    private fun downloadedSource(
        download: DownloadedChapter,
        index: Int,
        image: OutputImage,
    ) = RealTimeImageSource.Downloaded(image) { outputs.open(download, index) }

    /** How a downloaded image is served to the web reader, decided without converting it. */
    private fun served(source: RealTimeImageSource.Downloaded): ServedImageEncoding =
        conversion?.announce(ImageConsumer.WEB_READER, source) ?: ServedImageEncoding(source.image.contentType, "")

    private fun imageKey(
        reading: Reading,
        index: Int,
    ) = "${reading.visit?.operationPrefix.orEmpty()}image:${reading.id}:$index"

    private fun saveOpening(reading: Reading) {
        val ttl = ttl()
        if (!readings.save(reading, ttl)) throw ReaderFailure(ReaderFailure.READING_EXPIRED)
        opened(reading, ttl)
    }

    private fun ttl(): Long = cacheSettings.catalogCacheSettings().detailsTtlMinutes * 60_000L

    private fun looksLikeMarkup(input: InputStream): Boolean {
        input.mark(PEEK)
        val head = input.readNBytes(PEEK)
        input.reset()
        val first = head.firstOrNull { it.toInt().toChar() !in " \t\r\n" } ?: return true
        return first == '<'.code.toByte()
    }

    private companion object {
        const val MAX_ID = 512
        const val POLL_MILLIS = 50L
        const val PEEK = 64
        val ACTIVE = setOf(SourceWorkState.RUNNING, SourceWorkState.WAITING)
        val UNREADABLE = setOf("SOURCE_NOT_INSTALLED", "SOURCE_UNAVAILABLE", "SOURCE_UNINSTALL_IN_PROGRESS")
    }
}

private fun token(): String = HexFormat.of().formatHex(ByteArray(24).also(SecureRandom()::nextBytes))
