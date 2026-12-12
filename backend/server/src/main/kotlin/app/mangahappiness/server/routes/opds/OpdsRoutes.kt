package app.mangahappiness.server.routes.opds

import app.mangahappiness.application.ReadingApiFailure
import app.mangahappiness.application.models.OpdsChapter
import app.mangahappiness.application.models.OpdsChapterPage
import app.mangahappiness.application.models.OpdsWorkPage
import app.mangahappiness.application.models.ReadingClient
import app.mangahappiness.application.models.ReadingWork
import app.mangahappiness.application.services.OpdsService
import app.mangahappiness.domain.models.progress.ReadingState
import app.mangahappiness.server.http.CacheControls
import app.mangahappiness.server.http.blocking
import app.mangahappiness.server.http.components
import app.mangahappiness.server.http.pathParameter
import app.mangahappiness.server.http.query
import app.mangahappiness.server.http.rawHeader
import app.mangahappiness.server.http.readingClient
import app.mangahappiness.server.http.respondStream
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.OutgoingContent
import io.ktor.server.application.ApplicationCall
import io.ktor.server.response.respond
import io.ktor.server.response.respondBytes
import io.ktor.server.routing.Route
import io.ktor.server.routing.application
import io.ktor.server.routing.get
import io.ktor.server.routing.head
import io.ktor.server.routing.route
import io.ktor.utils.io.ByteWriteChannel
import io.ktor.utils.io.jvm.javaio.toOutputStream
import io.ktor.utils.io.writeFully
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import java.net.URLEncoder

/**
 * The OPDS 1.2 catalog with OPDS-PSE of the key owner's personal library, authenticated by HTTP Basic
 * with the user `opds` and a key as the password (see `RequestAuthentication`). Feeds are Atom, every
 * response is `no-store`, links are absolute paths under the deployment prefix and the fixed labels
 * follow the owner's language. Works and chapters are those of the reading API, with its ids.
 */
internal fun Route.opdsRoutes() {
    val opds = application.components.opds.service
    val reading = application.components.reading.readingApi
    val languages = application.components.accounts.languages
    val base = "${application.components.basePath.prefix}$BASE"

    suspend fun ApplicationCall.feed(build: (Labels) -> OpdsAtomFeed) {
        val client = readingClient()
        val labels =
            blocking {
                Labels(
                    OpdsMessages.language(languages.read(client.user.id).language, request.headers[HttpHeaders.AcceptLanguage]),
                    client,
                    base,
                )
            }
        val feed = blocking { build(labels) }
        response.headers.append(HttpHeaders.CacheControl, CacheControls.NO_STORE)
        rawHeader(HttpHeaders.ContentType, "${feed.type};charset=utf-8")
        respondBytes(OpdsAtomWriter.write(feed))
    }

    route(BASE) {
        get {
            call.feed { labels ->
                val entries =
                    listOf("library", "categories", "history", "updates").map { name ->
                        OpdsAtomEntry(
                            "urn:manga-happiness:$name",
                            labels.text("root.$name.title"),
                            now(),
                            labels.text("root.$name.content"),
                            links =
                                listOf(
                                    OpdsAtomLink(
                                        "subsection",
                                        "$base/$name",
                                        if (name == "library" ||
                                            name == "categories"
                                        ) {
                                            OpdsAtomWriter.NAVIGATION
                                        } else {
                                            OpdsAtomWriter.ACQUISITION
                                        },
                                    ),
                                ),
                        )
                    }
                OpdsAtomFeed("urn:manga-happiness:root", labels.text("catalog.title"), now(), false, labels.common(base), entries)
            }
        }
        get("/search") {
            val client = call.readingClient()
            val language =
                call.blocking {
                    OpdsMessages.language(
                        languages.read(client.user.id).language,
                        call.request.headers[HttpHeaders.AcceptLanguage],
                    )
                }
            call.response.headers.append(HttpHeaders.CacheControl, CacheControls.NO_STORE)
            call.rawHeader(HttpHeaders.ContentType, "${OpdsAtomWriter.OPENSEARCH};charset=utf-8")
            call.respondBytes(
                OpdsAtomWriter.openSearch(
                    OpdsMessages.text(language, "catalog.title"),
                    OpdsMessages.text(language, "search.description"),
                    "$base/library?q={searchTerms}",
                ),
            )
        }
        get("/library") {
            val query = call.query("q")?.trim()?.takeIf { it.isNotEmpty() }
            val page = page(call.query("page"))
            call.feed { labels ->
                val works = opds.library(labels.client, query, page)
                val self = "$base/library" + (query?.let { "?q=${encode(it)}" } ?: "")
                val title = query?.let { labels.text("search.title", "query" to it) } ?: labels.text("root.library.title")
                labels.works("urn:manga-happiness:library" + (query?.let { ":search:$it" } ?: ""), title, self, works)
            }
        }
        get("/categories") {
            call.feed { labels ->
                val entries =
                    opds.categories(labels.client).map { category ->
                        OpdsAtomEntry(
                            "urn:manga-happiness:category:${category.id}",
                            category.name,
                            now(),
                            links =
                                listOf(
                                    OpdsAtomLink("subsection", "$base/categories/${encode(category.id)}", OpdsAtomWriter.NAVIGATION),
                                ),
                        )
                    }
                OpdsAtomFeed(
                    "urn:manga-happiness:categories",
                    labels.text("root.categories.title"),
                    now(),
                    false,
                    labels.common("$base/categories"),
                    entries,
                )
            }
        }
        get("/categories/{categoryId}") {
            val categoryId = call.pathParameter("categoryId")
            val page = page(call.query("page"))
            call.feed { labels ->
                val (category, works) = opds.category(labels.client, categoryId, page)
                labels.works("urn:manga-happiness:category:${category.id}", category.name, "$base/categories/${encode(category.id)}", works)
            }
        }
        get("/history") {
            val cursor = call.query("cursor")
            call.feed { labels ->
                labels.chapters(
                    "urn:manga-happiness:history",
                    labels.text("root.history.title"),
                    "$base/history",
                    opds.history(labels.client, cursor),
                )
            }
        }
        get("/updates") {
            val cursor = call.query("cursor")
            call.feed { labels ->
                labels.chapters(
                    "urn:manga-happiness:updates",
                    labels.text("root.updates.title"),
                    "$base/updates",
                    opds.updates(labels.client, cursor),
                )
            }
        }
        get("/works/{libraryId}") {
            val libraryId = call.pathParameter("libraryId")
            val page = page(call.query("page"))
            call.feed { labels ->
                val feed = opds.work(labels.client, libraryId, page)
                val self = "$base/works/${encode(libraryId)}"
                val links =
                    labels.common(self, OpdsAtomWriter.ACQUISITION) + pages(self, feed.page, feed.hasNext, OpdsAtomWriter.ACQUISITION)
                val cover = labels.cover(feed.work)
                OpdsAtomFeed(
                    "urn:manga-happiness:work:${feed.work.libraryId}",
                    title(feed.work),
                    now(),
                    true,
                    links,
                    feed.chapters.map { labels.chapter(it, withWork = false, cover = cover) },
                )
            }
        }
        get("/works/{libraryId}/cover") {
            val owner = call.readingClient().user.id
            val libraryId = call.pathParameter("libraryId")
            val cover = call.blocking { reading.cover(owner, libraryId) }
            val input = call.blocking { cover.open() }
            call.response.headers.append(HttpHeaders.CacheControl, CacheControls.NO_STORE)
            call.response.headers.append("X-Content-Type-Options", "nosniff")
            call.respondStream(cover.contentType, cover.length, input)
        }
        // The whole chapter as a CBZ: the stored file as it is (with ranges), or one written on the fly.
        // Once fully sent, it completes the chapter when the key marks downloads read; HEAD never does.
        get("/chapters/{chapterId}/file") { call.archive(opds, head = false) }
        head("/chapters/{chapterId}/file") { call.archive(opds, head = true) }
        // One image of the page stream, as the OPDS rule serves it; once ready to send, it counts as
        // reading progress when the key records it. A client that leaves interrupts the wait and the conversion.
        get("/chapters/{chapterId}/versions/{version}/pages/{pageNumber}") {
            val client = call.readingClient()
            val chapterId = call.pathParameter("chapterId")
            val version = call.pathParameter("version")
            val index =
                call.pathParameter("pageNumber").takeIf { it.length <= 6 && it.all(Char::isDigit) }?.toIntOrNull()
                    ?: throw ReadingApiFailure(ReadingApiFailure.PAGE_NOT_FOUND)
            val page = runInterruptible(call.components.blocking) { opds.page(client, chapterId, version, index) }
            // A failure to record never fails the image.
            runCatching { call.blocking { page.record() } }
            call.response.headers.append(HttpHeaders.CacheControl, CacheControls.NO_STORE)
            call.response.headers.append("X-Content-Type-Options", "nosniff")
            call.respondStream(page.content.contentType, page.content.contentLength, page.content.input)
        }
    }
}

/** The fixed labels in the owner's [language], and the builders that use them, for one request. */
private class Labels(
    val language: String,
    val client: ReadingClient,
    val base: String,
) {
    fun text(
        key: String,
        vararg parameters: Pair<String, Any>,
    ): String = OpdsMessages.text(language, key, *parameters)

    /** The `self`, `start` and `search` links every feed carries. */
    fun common(
        self: String,
        type: String = OpdsAtomWriter.NAVIGATION,
    ): List<OpdsAtomLink> =
        listOf(
            OpdsAtomLink("self", self, type),
            OpdsAtomLink("start", base, OpdsAtomWriter.NAVIGATION, text("catalog.title")),
            OpdsAtomLink("search", "$base/search", OpdsAtomWriter.OPENSEARCH),
        )

    fun works(
        id: String,
        title: String,
        self: String,
        works: OpdsWorkPage,
    ): OpdsAtomFeed =
        OpdsAtomFeed(
            id,
            title,
            now(),
            false,
            common(self) + pages(self, works.page, works.hasNext, OpdsAtomWriter.NAVIGATION),
            works.works.map { work ->
                val manga = work.entry.snapshot.details.manga
                OpdsAtomEntry(
                    "urn:manga-happiness:work:${work.libraryId}",
                    manga.title,
                    work.entry.addedAt,
                    manga.description?.takeIf { it.isNotBlank() },
                    links =
                        listOf(OpdsAtomLink("subsection", "$base/works/${encode(work.libraryId)}", OpdsAtomWriter.ACQUISITION)) +
                            cover(work),
                )
            },
        )

    fun chapters(
        id: String,
        title: String,
        self: String,
        page: OpdsChapterPage,
    ): OpdsAtomFeed {
        val next = page.next?.let { listOf(OpdsAtomLink("next", "$self?cursor=${encode(it)}", OpdsAtomWriter.ACQUISITION)) }.orEmpty()
        return OpdsAtomFeed(
            id,
            title,
            now(),
            true,
            common(self, OpdsAtomWriter.ACQUISITION) + next,
            page.chapters.map { chapter(it, withWork = true, cover = emptyList()) },
        )
    }

    /** The image and thumbnail links of [work]'s local cover, none without one. */
    fun cover(work: ReadingWork): List<OpdsAtomLink> {
        val stored = work.cover ?: return emptyList()
        val href = "$base/works/${encode(work.libraryId)}/cover?v=${encode(stored.version)}"
        return listOf(
            OpdsAtomLink(OpdsAtomWriter.IMAGE_REL, href, stored.contentType),
            OpdsAtomLink(OpdsAtomWriter.THUMBNAIL_REL, href, stored.contentType),
        )
    }

    fun chapter(
        chapter: OpdsChapter,
        withWork: Boolean,
        cover: List<OpdsAtomLink>,
    ): OpdsAtomEntry {
        val name = chapter.name.takeIf { it.isNotBlank() } ?: text("chapter.untitled", "number" to (chapter.number ?: "?"))
        val shown = if (withWork) text("chapter.work", "work" to chapter.workTitle, "chapter" to name) else name
        val title = if (client.opds.titleState) "${state(chapter)} $shown" else shown
        val links = mutableListOf<OpdsAtomLink>()
        val id = chapter.chapterId
        val version = chapter.version
        val lastRead = chapter.lastRead
        if (id != null && version != null) {
            links +=
                OpdsAtomLink(
                    OpdsAtomWriter.ACQUISITION_REL,
                    "$base/chapters/${encode(id)}/file",
                    client.opds.cbzMediaType.mediaType,
                    text("link.download"),
                )
            links +=
                OpdsAtomLink(
                    OpdsAtomWriter.STREAM_REL,
                    "$base/chapters/${encode(id)}/versions/${encode(version)}/pages/{pageNumber}",
                    chapter.streamType ?: "image/jpeg",
                    text(if (chapter.lastRead != null) "link.continue" else "link.read"),
                    pseCount = chapter.pageCount,
                    pseLastRead = chapter.lastRead,
                    pseLastReadDate = chapter.lastReadAt,
                )
            links += cover
        }
        if (withWork) {
            links += OpdsAtomLink("related", "$base/works/${encode(chapter.libraryId)}", OpdsAtomWriter.ACQUISITION, text("link.work"))
        }
        val content =
            when {
                id == null -> null
                lastRead != null -> text("chapter.progress", "page" to lastRead, "count" to chapter.pageCount)
                else -> text("chapter.pages", "count" to chapter.pageCount)
            }
        return OpdsAtomEntry(
            "urn:manga-happiness:chapter:${id ?: "${chapter.libraryId}:${chapter.name}"}",
            title,
            chapter.date,
            content,
            links = links,
        )
    }

    /** The reading state glyphs: read, in progress or unread, then downloaded when readable. */
    private fun state(chapter: OpdsChapter): String {
        val read =
            when (chapter.state) {
                ReadingState.READ -> '●'
                ReadingState.READING -> '◐'
                else -> '○'
            }
        return if (chapter.chapterId != null) "[$read↧]" else "[$read]"
    }
}

private const val BASE = "/api/opds/v1.2"
private const val ARCHIVE_BUFFER = 64 * 1024

/** Sends the whole chapter as a CBZ, completing it for the owner once every byte went out of a full response. */
private suspend fun ApplicationCall.archive(
    opds: OpdsService,
    head: Boolean,
) {
    val client = readingClient()
    val chapterId = pathParameter("chapterId")
    val archive = blocking { opds.archive(client, chapterId) }
    response.headers.append(HttpHeaders.CacheControl, CacheControls.NO_STORE)
    response.headers.append("X-Content-Type-Options", "nosniff")
    response.headers.append(HttpHeaders.ContentDisposition, disposition(archive.fileName))
    rawHeader(HttpHeaders.ContentType, archive.mediaType)
    val dispatcher = components.blocking
    val stored = archive.stored
    if (stored != null) response.headers.append(HttpHeaders.AcceptRanges, "bytes")
    if (head) {
        val length = stored?.length
        return respond(
            object : OutgoingContent.NoContent() {
                override val contentLength: Long? = length
            },
        )
    }
    var complete = false
    if (stored != null) {
        val range = range(request.headers[HttpHeaders.Range], stored.length)
        if (range == UNSATISFIABLE) {
            response.headers.append(HttpHeaders.ContentRange, "bytes */${stored.length}")
            return respond(HttpStatusCode.RequestedRangeNotSatisfiable, "")
        }
        val (start, end) = range ?: (0L to stored.length - 1)
        if (range != null) response.headers.append(HttpHeaders.ContentRange, "bytes $start-$end/${stored.length}")
        val input = blocking { stored.open(start) }
        respond(
            object : OutgoingContent.WriteChannelContent() {
                override val contentLength: Long = end - start + 1
                override val status: HttpStatusCode = if (range != null) HttpStatusCode.PartialContent else HttpStatusCode.OK

                override suspend fun writeTo(channel: ByteWriteChannel) {
                    input.use { stream ->
                        val buffer = ByteArray(ARCHIVE_BUFFER)
                        var left = contentLength
                        while (left > 0) {
                            val read = withContext(dispatcher) { stream.read(buffer, 0, minOf(buffer.size.toLong(), left).toInt()) }
                            if (read < 0) break
                            channel.writeFully(buffer, 0, read)
                            left -= read
                        }
                        channel.flush()
                        complete = left == 0L && range == null
                    }
                }
            },
        )
    } else {
        val write = checkNotNull(archive.write)
        respond(
            object : OutgoingContent.WriteChannelContent() {
                override suspend fun writeTo(channel: ByteWriteChannel) {
                    val job = currentCoroutineContext()[Job]
                    withContext(dispatcher) {
                        val output = channel.toOutputStream()
                        write(output) { job?.isActive == false }
                        output.flush()
                    }
                    channel.flush()
                    complete = true
                }
            },
        )
    }
    if (complete) runCatching { blocking { opds.downloaded(client, chapterId) } }
}

private val UNSATISFIABLE = -1L to -1L

/** The single byte range of [header] within [length], null for the whole file, or [UNSATISFIABLE]. */
private fun range(
    header: String?,
    length: Long,
): Pair<Long, Long>? {
    val spec = header?.trim()?.takeIf { it.startsWith("bytes=") }?.removePrefix("bytes=") ?: return null
    if (',' in spec) return null
    val (first, last) = spec.split('-', limit = 2).takeIf { it.size == 2 } ?: return null
    val range =
        when {
            first.isEmpty() -> last.toLongOrNull()?.takeIf { it > 0 }?.let { maxOf(0, length - it) to length - 1 }
            else -> first.toLongOrNull()?.let { start -> start to (last.toLongOrNull()?.coerceAtMost(length - 1) ?: (length - 1)) }
        } ?: return null
    return if (range.first > range.second || range.first >= length) UNSATISFIABLE else range
}

/** `attachment` with an ASCII fallback name and the UTF-8 one. */
private fun disposition(name: String): String {
    val ascii = name.map { if (it.code in 0x20..0x7e && it != '"' && it != '\\') it else '_' }.joinToString("")
    return "attachment; filename=\"$ascii\"; filename*=UTF-8''${encode(name)}"
}

private fun now(): Long = System.currentTimeMillis()

private fun title(work: ReadingWork): String = work.entry.snapshot.details.manga.title

private fun encode(value: String): String = URLEncoder.encode(value, Charsets.UTF_8).replace("+", "%20")

/** The `previous` and `next` links of a numbered page. */
private fun pages(
    self: String,
    page: Int,
    hasNext: Boolean,
    type: String,
): List<OpdsAtomLink> {
    val separator = if ('?' in self) '&' else '?'
    return listOfNotNull(
        OpdsAtomLink("previous", "$self${separator}page=${page - 1}", type).takeIf { page > 1 },
        OpdsAtomLink("next", "$self${separator}page=${page + 1}", type).takeIf { hasNext },
    )
}

private fun page(value: String?): Int {
    if (value == null) return 1
    return value.takeIf { it.length <= 6 && it.all(Char::isDigit) }?.toIntOrNull()?.takeIf { it >= 1 }
        ?: throw ReadingApiFailure(ReadingApiFailure.INVALID_REQUEST)
}
