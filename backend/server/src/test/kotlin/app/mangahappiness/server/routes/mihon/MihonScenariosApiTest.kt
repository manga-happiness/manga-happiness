package app.mangahappiness.server.routes.mihon

import app.mangahappiness.application.models.MihonBackup
import app.mangahappiness.application.models.MihonCategory
import app.mangahappiness.application.models.MihonChapter
import app.mangahappiness.application.models.MihonSource
import app.mangahappiness.application.models.MihonTracking
import app.mangahappiness.application.models.MihonWork
import app.mangahappiness.application.models.MihonWorkIdentity
import app.mangahappiness.application.models.TrackerWork
import app.mangahappiness.application.repositories.LibraryRepository
import app.mangahappiness.application.stores.MihonImportStore
import app.mangahappiness.application.stores.PersonalLibraryStore
import app.mangahappiness.application.stores.ReadingProgressStore
import app.mangahappiness.application.stores.SourceInstallationStore
import app.mangahappiness.application.stores.TrackerConnectionStore
import app.mangahappiness.application.stores.TrackerLinkStore
import app.mangahappiness.domain.models.catalog.CatalogSnapshot
import app.mangahappiness.domain.models.catalog.Chapter
import app.mangahappiness.domain.models.catalog.Manga
import app.mangahappiness.domain.models.catalog.MangaDetails
import app.mangahappiness.domain.models.progress.ChapterIdentity
import app.mangahappiness.domain.models.progress.ProgressChange
import app.mangahappiness.domain.models.progress.ReadingPosition
import app.mangahappiness.domain.models.progress.ReadingState
import app.mangahappiness.domain.models.source.AvailableSource
import app.mangahappiness.domain.models.source.SourceDescriptor
import app.mangahappiness.domain.models.source.SourcePackageReference
import app.mangahappiness.domain.models.source.SourceReference
import app.mangahappiness.domain.models.source.lifecycle.SourceInstallation
import app.mangahappiness.domain.models.source.lifecycle.SourceOriginKind
import app.mangahappiness.domain.models.tracker.TrackerWorkKey
import app.mangahappiness.infrastructure.mihon.TachibkCodec
import app.mangahappiness.server.testing.JsonNode
import app.mangahappiness.server.testing.RunnerFixture
import app.mangahappiness.server.testing.TestJson
import app.mangahappiness.server.testing.TestServer
import app.mangahappiness.server.testing.TestSessions
import com.sun.net.httpserver.HttpServer
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInfo
import org.junit.jupiter.api.Timeout
import org.junit.jupiter.api.io.TempDir
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.net.InetSocketAddress
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.file.Files
import java.nio.file.Path
import java.time.Duration
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

/**
 * Mihon import scenarios beyond the main flow: ambiguous sources and manual destinations, chapters
 * matched by canonical number, progress and links that already exist, tracker credentials of the
 * file (against a local Kitsu), and the shared catalog import with automatic inclusion.
 */
@Timeout(240)
class MihonScenariosApiTest {
    @TempDir lateinit var directory: Path
    private val json = TestJson
    private val http = HttpClient.newHttpClient()
    private val codec = TachibkCodec()
    private var identityMode = "offline"
    private lateinit var kitsu: HttpServer
    private lateinit var control: Path

    @BeforeEach
    fun start(info: TestInfo) {
        val online = info.displayName.contains("online")
        identityMode = if (online) "online" else "offline"
        control = Files.writeString(directory.resolve("control.json"), """{"chapterCount":3}""")
        // A local Kitsu: the token `good` belongs to account 77, `other` to account 88, anything else is refused.
        kitsu = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        kitsu.createContext("/") { exchange ->
            val bearer =
                exchange.requestHeaders
                    .getFirst("Authorization")
                    .orEmpty()
                    .removePrefix("Bearer ")
            val (status, body) =
                when {
                    exchange.requestURI.path.endsWith("/token") -> {
                        200 to """{"access_token":"good","token_type":"bearer","expires_in":2592000,"refresh_token":"r"}"""
                    }

                    bearer == "good" -> {
                        200 to """{"data":[{"id":"77","type":"users","attributes":{"name":"Ana"}}]}"""
                    }

                    bearer == "other" -> {
                        200 to """{"data":[{"id":"88","type":"users","attributes":{"name":"Bia"}}]}"""
                    }

                    else -> {
                        401 to """{"errors":[{"title":"Invalid token"}]}"""
                    }
                }
            val bytes = body.toByteArray()
            exchange.responseHeaders.add("Content-Type", "application/vnd.api+json")
            exchange.sendResponseHeaders(status, bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }
        }
        kitsu.start()
    }

    @AfterEach
    fun stop() {
        kitsu.stop(0)
    }

    private fun app(): TestServer =
        TestServer.start(
            directory,
            properties =
                mapOf(
                    "manga.trackers.kitsu.api-base" to "http://127.0.0.1:${kitsu.address.port}/api/edge",
                    "manga.trackers.kitsu.token-url" to "http://127.0.0.1:${kitsu.address.port}/api/oauth/token",
                ),
        )

    private fun call(
        app: TestServer,
        path: String,
        method: String = "GET",
        body: String? = null,
        cookie: String = TestSessions.cookie(app),
    ): HttpResponse<String> {
        val builder =
            HttpRequest
                .newBuilder(URI("${app.base}/api$path"))
                .timeout(Duration.ofSeconds(60))
                .header("Cookie", cookie)
        if (body != null) builder.header("Content-Type", "application/json")
        if (method != "GET") builder.header("Origin", app.base)
        builder.method(method, body?.let(HttpRequest.BodyPublishers::ofString) ?: HttpRequest.BodyPublishers.noBody())
        return http.send(builder.build(), HttpResponse.BodyHandlers.ofString())
    }

    private fun upload(
        app: TestServer,
        path: String,
        bytes: ByteArray,
        cookie: String,
    ): HttpResponse<String> =
        http.send(
            HttpRequest
                .newBuilder(URI("${app.base}/api$path"))
                .header("Cookie", cookie)
                .header("Origin", app.base)
                .header("Content-Type", "application/octet-stream")
                .POST(HttpRequest.BodyPublishers.ofByteArray(bytes))
                .build(),
            HttpResponse.BodyHandlers.ofString(),
        )

    private fun HttpResponse<String>.tree(): JsonNode = json.readTree(body())

    private fun JsonNode.work(key: Int): JsonNode = path("works").first { it.path("key").asInt() == key }

    private fun waitFor(
        app: TestServer,
        path: String,
        state: String,
        cookie: String,
    ): JsonNode {
        val deadline = System.nanoTime() + Duration.ofSeconds(60).toNanos()
        while (true) {
            val session = call(app, path, cookie = cookie).tree()
            if (session.path("state").asString() == state) return session
            check(System.nanoTime() < deadline) { "Mihon session did not reach $state: $session" }
            Thread.sleep(50)
        }
    }

    private fun install(
        app: TestServer,
        sourceId: String,
        upstream: Long?,
        mode: String? = "offline",
        accepted: List<Long> = emptyList(),
        stats: Path? = null,
    ) {
        if (sourceId == "test.kotlin") {
            // The source the runner executes: its real package, with this test's upstream identity.
            RunnerFixture.install(
                app,
                directory.resolve("business"),
                control,
                stats = stats,
                identityMode = mode ?: identityMode,
                accepted = accepted.map { it.toString() },
            ) {
                it.copy(upstreamSourceId = upstream?.toString(), upstreamIdentity = mode)
            }
            return
        }
        val source =
            AvailableSource(
                SourceDescriptor(
                    sourceId,
                    sourceId,
                    "en-us",
                    "1.0.0",
                    emptyMap(),
                    upstreamSourceId = upstream?.toString(),
                    upstreamIdentity = mode,
                    acceptedUpstreamSourceIds = accepted.map { it.toString() },
                ),
                1,
                1,
                "a".repeat(64),
                1,
                true,
                null,
                false,
                SourcePackageReference("{}"),
            )
        app
            .get(SourceInstallationStore::class.java)
            .createInstallation(SourceInstallation(sourceId, "injected", SourceOriginKind.LOCAL_BUNDLED, null, null, source, 1))
    }

    private fun waitForCalls(
        stats: Path,
        name: String,
        count: Int,
    ) {
        val deadline = System.nanoTime() + Duration.ofSeconds(15).toNanos()
        while (System.nanoTime() < deadline) {
            val observed = runCatching { json.readTree(Files.readString(stats)).path(name).asInt() }.getOrNull()
            if (observed == count) return
            Thread.sleep(25)
        }
        error("Expected $count $name calls from the source fixture")
    }

    /** The runner work as a server catalog work (chapters 3, 2 and 1); returns its library ID. */
    private fun catalogWork(app: TestServer): String {
        assertEquals(200, call(app, "/catalog/test.kotlin/search", "POST", """{"query":"Controlled"}""").statusCode())
        assertEquals(200, call(app, "/catalog/test.kotlin/9007199254740993/details", "POST").statusCode())
        return call(app, "/library/test.kotlin/9007199254740993", "PUT")
            .tree()
            .path("manga")
            .path("libraryId")
            .asString()
    }

    /** A server catalog work of a source without a runner, listing one chapter; returns its library ID. */
    private fun libraryWork(
        app: TestServer,
        sourceId: String,
        mangaId: String,
        title: String = "Work $mangaId",
    ): String =
        app
            .get(LibraryRepository::class.java)
            .add(
                CatalogSnapshot(
                    MangaDetails(
                        Manga(SourceReference(sourceId, mangaId, """{"id":"$mangaId"}"""), title),
                        listOf(Chapter(SourceReference(sourceId, "$mangaId-1", """{"id":"$mangaId-1"}"""), mangaId, "Capítulo 1", "1")),
                    ),
                    1,
                ),
            ).libraryId

    private fun reader(
        app: TestServer,
        name: String,
        role: String = "reader",
    ): Pair<String, String> {
        val created = call(app, "/users", "POST", """{"username":"$name","password":"$name-password","role":"$role"}""")
        assertEquals(200, created.statusCode(), created.body())
        return created.tree().path("id").asString() to TestSessions.signIn("${app.base}/api", "/auth/login", name, "$name-password")
    }

    /** A gzip backup of [works] whose private preferences hold the Kitsu token JSON when [kitsuToken] is given. */
    private fun backup(
        works: List<MihonWork>,
        kitsuToken: String? = null,
        extra: List<MihonWork> = emptyList(),
        sources: List<MihonSource> = listOf(MihonSource(UPSTREAM, "Fixture")),
        categories: List<MihonCategory> = emptyList(),
    ): ByteArray {
        val written =
            ByteArrayOutputStream()
                .also {
                    codec.write(
                        MihonBackup(works + extra, categories, sources = sources),
                        it,
                    )
                }.toByteArray()
        val raw = GZIPInputStream(ByteArrayInputStream(written)).use { it.readBytes() }
        val preference =
            kitsuToken?.let {
                val created = System.currentTimeMillis() / 1000
                val tokenJson =
                    """{"access_token":"$it","token_type":"bearer","created_at":$created,""" +
                        """"expires_in":2592000,"refresh_token":null}"""
                field(
                    104,
                    field(1, "__PRIVATE_track_token_3".toByteArray()) +
                        field(
                            2,
                            field(1, "eu.kanade.tachiyomi.data.backup.models.StringPreferenceValue".toByteArray()) +
                                field(2, field(1, tokenJson.toByteArray())),
                        ),
                )
            } ?: ByteArray(0)
        return ByteArrayOutputStream().also { out -> GZIPOutputStream(out).use { it.write(raw + preference) } }.toByteArray()
    }

    /** One length-delimited protobuf field. */
    private fun field(
        number: Int,
        value: ByteArray,
    ): ByteArray {
        val out = ByteArrayOutputStream()

        fun varint(start: Long) {
            var v = start
            while (v and 0x7fL.inv() != 0L) {
                out.write(((v and 0x7f) or 0x80).toInt())
                v = v ushr 7
            }
            out.write(v.toInt())
        }
        varint(((number shl 3) or 2).toLong())
        varint(value.size.toLong())
        out.write(value)
        return out.toByteArray()
    }

    private fun work(
        url: String,
        vararg chapters: MihonChapter,
        tracking: List<MihonTracking> = emptyList(),
        source: Long = UPSTREAM,
        categories: List<Long> = emptyList(),
    ) = MihonWork(source = source, url = url, title = "Backup", chapters = chapters.toList(), categories = categories, tracking = tracking)

    @Test
    fun `server review falls back to the exact title in the same source and lets the curator replace it`() {
        app().use { app ->
            install(app, "test.kotlin", UPSTREAM)
            val (_, curator) = reader(app, "exact-title", "curator")
            val file =
                backup(
                    listOf(
                        work("/old/1", source = LEGACY).copy(title = "Wire round trip"),
                        work("/old/2", source = LEGACY).copy(title = "Wire Round Trip"),
                        work("/different/1", source = PLAIN).copy(title = "Wire round trip"),
                    ),
                    sources = listOf(MihonSource(LEGACY, "Kotlin consumer fixture"), MihonSource(PLAIN, "Another source")),
                )
            val sessionId = upload(app, "/mihon/server", file, curator).tree().path("id").asString()
            val path = "/mihon/server/$sessionId"
            val review = waitFor(app, path, "REVIEW", curator)
            val exact = review.work(0)
            assertEquals("MATCHED", exact.path("state").asString(), review.toString())
            assertEquals("9007199254740993", exact.path("target").path("mangaId").asString())
            assertFalse(exact.path("manual").asBoolean())
            assertEquals("PENDING", review.work(1).path("state").asString())
            assertEquals("PENDING", review.work(2).path("state").asString())
            assertTrue(app.get<LibraryRepository>().library().isEmpty())

            val replacement = libraryWork(app, "different.source", "replacement")
            val chosen = call(app, "$path/works/0/target", "POST", """{"libraryId":"$replacement"}""", curator).tree().work(0)
            assertTrue(chosen.path("manual").asBoolean())
            assertEquals(replacement, chosen.path("target").path("libraryId").asString())
        }
    }

    @Test
    fun `a title found by search is ready even when the source does not recognize the backup work ID`() {
        app().use { app ->
            install(app, "test.kotlin", UPSTREAM)
            Files.writeString(control, """{"chapterCount":3,"missingMangaIds":["9007199254740993"]}""")
            val (_, curator) = reader(app, "unrecognized-work", "curator")
            val file = backup(listOf(work("/legacy-format/path").copy(title = "  Wire\u00a0 round trip  ")))
            val sessionId = upload(app, "/mihon/server", file, curator).tree().path("id").asString()
            val review = waitFor(app, "/mihon/server/$sessionId", "REVIEW", curator)
            val exact = review.work(0)
            assertEquals(
                "MATCHED",
                review
                    .path("sources")
                    .single()
                    .path("state")
                    .asString(),
            )
            assertEquals("MATCHED", exact.path("state").asString(), review.toString())
            assertEquals("9007199254740993", exact.path("target").path("mangaId").asString())
            assertTrue(app.get<LibraryRepository>().library().isEmpty())
        }
    }

    @Test
    fun `personal title fallback stays in the server catalog and leaves duplicate titles pending`() {
        app().use { app ->
            install(app, "plain.source", PLAIN, null)
            val entry = libraryWork(app, "plain.source", "exact", "Exact match")
            libraryWork(app, "plain.source", "duplicate-1", "Duplicate")
            libraryWork(app, "plain.source", "duplicate-2", "Duplicate")
            libraryWork(app, "different.source", "wrong-source", "Other library work")
            val (_, cookie) = reader(app, "exact-personal")
            val file =
                backup(
                    listOf(
                        work("/old/exact", source = LEGACY).copy(title = "Exact match"),
                        work("/old/duplicate", source = LEGACY).copy(title = "Duplicate"),
                        work("/old/other", source = LEGACY).copy(title = "Other library work"),
                    ),
                    sources = listOf(MihonSource(LEGACY, "plain.source")),
                )
            val sessionId = upload(app, "/mihon/personal", file, cookie).tree().path("id").asString()
            val review = waitFor(app, "/mihon/personal/$sessionId", "REVIEW", cookie)
            assertEquals("MATCHED", review.work(0).path("state").asString(), review.toString())
            assertEquals(
                entry,
                review
                    .work(0)
                    .path("target")
                    .path("libraryId")
                    .asString(),
            )
            assertEquals("PENDING", review.work(1).path("state").asString())
            assertEquals("PENDING", review.work(2).path("state").asString())
        }
    }

    @Test
    fun `personal review retries a title on the original source but only matches works in the server library`() {
        app().use { app ->
            install(app, "test.kotlin", UPSTREAM)
            libraryWork(app, "test.kotlin", "other")
            val (owner, cookie) = reader(app, "renamed-catalog-title")
            val file = backup(listOf(work("/old/unknown-id").copy(title = "Wire round trip")))
            val sessionId = upload(app, "/mihon/personal", file, cookie).tree().path("id").asString()
            val path = "/mihon/personal/$sessionId"
            val original = waitFor(app, path, "REVIEW", cookie).work(0)
            assertEquals("PENDING", original.path("state").asString())
            assertEquals(1, app.get<LibraryRepository>().library().size)

            val entry = libraryWork(app, "test.kotlin", "9007199254740993", "Local title after rename")
            assertEquals(200, call(app, "$path/resolve", "POST", cookie = cookie).statusCode())
            val retried = waitFor(app, path, "REVIEW", cookie).work(0)
            assertEquals("MATCHED", retried.path("state").asString(), retried.toString())
            assertEquals(entry, retried.path("target").path("libraryId").asString())
            assertEquals("Local title after rename", retried.path("target").path("title").asString())
            assertTrue(app.get<PersonalLibraryStore>().memberships(owner).isEmpty())
        }
    }

    @Test
    fun `a personal review uses the original source name to narrow an ambiguous ID`() {
        app().use { app ->
            install(app, "plain.source", PLAIN, null)
            install(app, "twin.source", PLAIN, null)
            install(app, "different.source", UPSTREAM, null)
            val original = libraryWork(app, "plain.source", "exact", "Exact match")
            val twin = libraryWork(app, "twin.source", "exact", "Exact match")
            libraryWork(app, "different.source", "exact", "Exact match")
            val (owner, cookie) = reader(app, "same-upstream-id")
            val file =
                backup(
                    listOf(work("/old/exact", source = PLAIN).copy(title = "Exact match")),
                    sources = listOf(MihonSource(PLAIN, "plain.source")),
                )
            val sessionId = upload(app, "/mihon/personal", file, cookie).tree().path("id").asString()
            val review = waitFor(app, "/mihon/personal/$sessionId", "REVIEW", cookie)
            val match = review.work(0)
            assertEquals("MATCHED", match.path("state").asString(), review.toString())
            assertEquals(original, match.path("target").path("libraryId").asString())
            assertFalse(match.path("manual").asBoolean())
            assertTrue(app.get<PersonalLibraryStore>().memberships(owner).isEmpty())

            val query = "/mihon/personal/catalog?query=EXACT%20MATCH"
            assertEquals(3, call(app, query, cookie = cookie).tree().toList().size)
            val chosenSource = call(app, "$query&source=twin.source", cookie = cookie).tree().single()
            assertEquals(twin, chosenSource.path("libraryId").asString())
            assertTrue(call(app, "$query&source=unknown.source", cookie = cookie).tree().toList().isEmpty())
        }
    }

    @Test
    fun `a personal backup with 35 favorites does not inflate the review with retired works and reading history`() {
        app().use { app ->
            val (_, cookie) = reader(app, "favorite-count")
            val favorites =
                (1..35).map { index ->
                    work("/current/$index").copy(title = "Current title $index", dateAdded = index.toLong())
                }
            val retired =
                (1..35).map { index ->
                    work("/retired/$index", source = LEGACY).copy(
                        title = "Former title $index",
                        favorite = false,
                        dateAdded = index.toLong(),
                    )
                }
            val history = (1..40).map { work("/history/$it", source = PLAIN).copy(title = "History $it", favorite = false) }
            val file = backup(favorites + retired + history)
            val sessionId = upload(app, "/mihon/personal", file, cookie).tree().path("id").asString()
            val review = waitFor(app, "/mihon/personal/$sessionId", "REVIEW", cookie)
            assertEquals(favorites.map { it.title }.toSet(), review.path("works").map { it.path("title").asString() }.toSet())
            assertEquals(35, review.path("works").toList().size)
        }
    }

    @Test
    fun `migrated and merged entries share a review and preserve progress from other sources`() {
        app().use { app ->
            install(app, "test.kotlin", UPSTREAM)
            val libraryId = catalogWork(app)
            val (owner, cookie) = reader(app, "migrated")
            val catalogResult = call(app, "/mihon/personal/catalog?query=Wire", cookie = cookie).tree().single()
            assertEquals("https://fixture.invalid/manga", catalogResult.path("url").asString())
            val coverUrl = catalogResult.path("coverUrl").asString()
            assertTrue(coverUrl.startsWith("/api/library/entries/$libraryId/cover"), coverUrl)
            assertEquals(200, call(app, coverUrl.removePrefix("/api"), cookie = cookie).statusCode())
            val tracker = MihonTracking(2, 77, 0, "", "Pick Me Up", 0f)
            val currentUrl = "/manga/9007199254740993"
            val dateAdded = 1_700_000_000_123L
            val file =
                backup(
                    listOf(
                        work(currentUrl, tracking = listOf(tracker)).copy(title = "Me Escolha", dateAdded = dateAdded),
                        work(
                            "/pick-me-up",
                            MihonChapter("/old/1", "Chapter 1", read = true, chapterNumber = 1f),
                            source = LEGACY,
                        ).copy(title = "Pick Me Up", favorite = false, dateAdded = dateAdded),
                        work("/tracked-alias", tracking = listOf(tracker), source = PLAIN).copy(title = "Choose Me"),
                        work("/merged", MihonChapter("/merged/2", "Chapter 2", read = true, chapterNumber = 2f), source = 6969L)
                            .copy(mergedWorks = listOf(MihonWorkIdentity(UPSTREAM, currentUrl))),
                        work("/unrelated", source = PLAIN).copy(title = "Pick Me Up"),
                    ),
                )
            val sessionId = upload(app, "/mihon/personal", file, cookie).tree().path("id").asString()
            val path = "/mihon/personal/$sessionId"
            val review = waitFor(app, path, "REVIEW", cookie)
            val rows = review.path("works").toList()
            assertEquals(2, rows.size, review.toString())
            assertEquals(
                libraryId,
                rows
                    .single { it.path("state").asString() == "MATCHED" }
                    .path("target")
                    .path("libraryId")
                    .asString(),
            )
            assertTrue(review.path("sources").none { it.path("upstreamId").asString() == "6969" })
            val unrelated = rows.single { it.path("state").asString() == "PENDING" }.path("key").asInt()
            assertEquals(200, call(app, "$path/works/$unrelated/skip", "POST", """{"skipped":true}""", cookie).statusCode())
            assertEquals(200, call(app, "$path/confirm", "POST", cookie = cookie).statusCode())
            waitFor(app, path, "REPORTED", cookie)
            val catalog = checkNotNull(app.get<LibraryRepository>().entryById(libraryId))
            val progress = app.get<ReadingProgressStore>()
            val imported = catalog.chapters.map { it.chapter }.filter { it.number in setOf("1", "2") }
            assertEquals(2, imported.size)
            for (chapter in imported) {
                assertTrue(
                    progress.chapter(owner, ChapterIdentity(chapter.reference.sourceId, chapter.mangaId, chapter.reference.id))?.read ==
                        true,
                )
            }
        }
    }

    @Test
    fun `ambiguous sources wait for a manual destination, chapters match by number and existing progress and links are kept`() {
        app().use { app ->
            install(app, "test.kotlin", UPSTREAM)
            install(app, "twin.source", UPSTREAM)
            // Declares its upstream ID but cannot convert identities.
            install(app, "plain.source", PLAIN, null)
            val runnerWork = catalogWork(app)
            // A catalog work of another source, listing chapters 1, 2 and 3 under its own IDs.
            val other =
                app
                    .get(LibraryRepository::class.java)
                    .add(
                        CatalogSnapshot(
                            MangaDetails(
                                Manga(SourceReference("other.source", "other-work", """{"id":"other-work"}"""), "Other work"),
                                listOf("1", "2", "3").map {
                                    Chapter(
                                        SourceReference("other.source", "other-$it", """{"id":"other-$it"}"""),
                                        "other-work",
                                        "Capítulo $it",
                                        it,
                                    )
                                },
                            ),
                            1,
                        ),
                    ).libraryId
            val (readerId, cookie) = reader(app, "ana")
            val personalStore = app.get(PersonalLibraryStore::class.java)
            // Already in the reader's collection: the runner work (in the backup) and two works that are not
            // in the backup, one of a source without conversion and one of a source no longer installed.
            val plain = libraryWork(app, "plain.source", "plain-work")
            val kept = libraryWork(app, "gone.source", "kept-work")
            personalStore.add(readerId, setOf(runnerWork, plain, kept))
            // Defaults chosen after the existing links: only the link the import creates takes them.
            val later = personalStore.createCategory(readerId, "Depois")
            personalStore.setDefaultCategories(readerId, setOf(later.id))
            app.get(ReadingProgressStore::class.java).save(
                readerId,
                ChapterIdentity("gone.source", "kept-work", "kept-work-1"),
                ProgressChange.Mark(true),
                0,
            )
            // The reader already went further than the backup in chapter 2 of the runner work.
            val progress = app.get(ReadingProgressStore::class.java)
            progress.save(
                readerId,
                ChapterIdentity("test.kotlin", "9007199254740993", "chapter-2"),
                ProgressChange.Position(ReadingPosition(20, 1, 20)),
                0,
            )
            val kitsuLink = listOf(MihonTracking(3, 555, trackingUrl = "https://kitsu.app/manga/555", title = "Remote"))
            val file =
                backup(
                    listOf(
                        work(
                            "/manga/9007199254740993",
                            MihonChapter("/chapter/chapter-1", "Capítulo 1", read = true, chapterNumber = 1f),
                            MihonChapter("/chapter/chapter-2", "Capítulo 2", lastPageRead = 12, chapterNumber = 2f),
                            tracking = kitsuLink,
                            categories = listOf(1),
                        ),
                        work(
                            "/manga/elsewhere",
                            MihonChapter("/a/1", "Capítulo 1", read = true, chapterNumber = 1f),
                            MihonChapter("/a/2.5", "Capítulo 2.5", read = true, chapterNumber = 2.5f),
                            MihonChapter("/a/3", "Capítulo 3", lastPageRead = 7, chapterNumber = 3f),
                            tracking = kitsuLink,
                            categories = listOf(1),
                        ),
                    ),
                    kitsuToken = "good",
                    extra = listOf(MihonWork(source = PLAIN, url = "/plain/1", title = "Plain")),
                    categories = listOf(MihonCategory("Lendo", 1)),
                )
            val sessionId = upload(app, "/mihon/personal", file, cookie).tree().path("id").asString()
            val review = waitFor(app, "/mihon/personal/$sessionId", "REVIEW", cookie)
            assertEquals(
                "AMBIGUOUS",
                review
                    .path("sources")
                    .path(0)
                    .path("state")
                    .asString(),
            )
            assertEquals(
                setOf("test.kotlin", "twin.source"),
                review
                    .path("sources")
                    .path(0)
                    .path("candidates")
                    .map { it.asString() }
                    .toSet(),
            )
            assertEquals("AMBIGUOUS_SOURCE", review.work(0).path("reason").asString())
            assertEquals("AMBIGUOUS_SOURCE", review.work(1).path("reason").asString())
            assertEquals("NO_CONVERSION", review.work(2).path("reason").asString())
            call(app, "/mihon/personal/$sessionId/works/2/skip", "POST", """{"skipped":true}""", cookie)

            // The file's Kitsu credential: validated by the provider, then saved as the reader's connection.
            assertEquals(
                "FOUND",
                review
                    .path("credentials")
                    .path(0)
                    .path("state")
                    .asString(),
            )
            assertFalse(review.toString().contains("\"good\""))
            val validated = call(app, "/mihon/personal/$sessionId/credentials/kitsu/validate", "POST", cookie = cookie).tree()
            assertEquals(
                "VALID",
                validated
                    .path("credentials")
                    .path(0)
                    .path("state")
                    .asString(),
            )
            assertEquals(
                "Ana",
                validated
                    .path("credentials")
                    .path(0)
                    .path("accountName")
                    .asString(),
            )
            val accepted = call(app, "/mihon/personal/$sessionId/credentials/kitsu/accept", "POST", cookie = cookie).tree()
            assertEquals(
                "ACCEPTED",
                accepted
                    .path("credentials")
                    .path(0)
                    .path("state")
                    .asString(),
            )
            val connection = app.get(TrackerConnectionStore::class.java).connections(readerId).single()
            assertEquals("77", connection.accountId)
            // The runner work already has a Kitsu link of the reader, which the import keeps.
            app
                .get(TrackerLinkStore::class.java)
                .save(readerId, connection.id, TrackerWorkKey.Library(runnerWork), TrackerWork("999", "Already linked"))

            // Manual destinations: the same work for the first, a work of another source for the second.
            call(app, "/mihon/personal/$sessionId/works/0/target", "POST", """{"libraryId":"$runnerWork"}""", cookie)
            val chosen = call(app, "/mihon/personal/$sessionId/works/1/target", "POST", """{"libraryId":"$other"}""", cookie).tree()
            assertTrue(chosen.work(1).path("manual").asBoolean())
            assertEquals(
                "other.source",
                chosen
                    .work(1)
                    .path("target")
                    .path("sourceId")
                    .asString(),
            )
            // A destination outside the catalog is refused.
            assertEquals(
                404,
                call(app, "/mihon/personal/$sessionId/works/1/target", "POST", """{"libraryId":"lib-missing"}""", cookie).statusCode(),
            )
            assertEquals(200, call(app, "/mihon/personal/$sessionId/confirm", "POST", cookie = cookie).statusCode())
            val report = waitFor(app, "/mihon/personal/$sessionId", "REPORTED", cookie)

            // Progress: the backup's read chapter is applied, the reader's further position is kept.
            val runnerProgress = progress.work(readerId, "test.kotlin", "9007199254740993").associateBy { it.chapter.chapterId }
            assertEquals(ReadingState.READ, runnerProgress.getValue("chapter-1").state)
            assertEquals(20, runnerProgress.getValue("chapter-2").position?.sourcePage)
            // Another source: chapters 1 and 3 by canonical number, 2.5 has no equivalent and is reported.
            val otherProgress = progress.work(readerId, "other.source", "other-work").associateBy { it.chapter.chapterId }
            assertEquals(ReadingState.READ, otherProgress.getValue("other-1").state)
            assertEquals(7, otherProgress.getValue("other-3").position?.sourcePage)
            assertFalse(otherProgress.containsKey("other-2"))
            assertEquals(
                1,
                report
                    .work(1)
                    .path("result")
                    .path("chaptersUnmatched")
                    .asInt(),
            )

            // Links: the existing one is kept, the missing one is created on the reader's connection.
            assertEquals(
                "KEPT_EXISTING",
                report
                    .work(0)
                    .path("links")
                    .path(0)
                    .path("state")
                    .asString(),
            )
            assertEquals(
                "CREATED",
                report
                    .work(1)
                    .path("links")
                    .path(0)
                    .path("state")
                    .asString(),
            )
            val links = app.get(TrackerLinkStore::class.java)
            assertEquals("999", links.links(readerId, TrackerWorkKey.Library(runnerWork)).single().remoteId)
            assertEquals("555", links.links(readerId, TrackerWorkKey.Library(other)).single().remoteId)
            assertTrue(app.get(PersonalLibraryStore::class.java).contains(readerId, other))
            // Categories: the new link takes the account's defaults plus the backup's; the existing one only the backup's.
            val reading = personalStore.categories(readerId).single { it.name == "Lendo" }
            assertEquals(setOf(later.id, reading.id), personalStore.memberships(readerId)[other])
            assertEquals(setOf(reading.id), personalStore.memberships(readerId)[runnerWork])
            // The existing entry is kept and works missing from the backup stay with their progress.
            assertEquals(setOf(runnerWork, plain, kept, other), personalStore.works(readerId).map { it.libraryId }.toSet())
            assertEquals(
                ReadingState.READ,
                progress.chapter(readerId, ChapterIdentity("gone.source", "kept-work", "kept-work-1"))?.state,
            )
            // The export lists the works it leaves out, with the reason, before generating the file.
            val preview = call(app, "/mihon/export", cookie = cookie).tree().associate { it.path("libraryId").asString() to it }
            assertTrue(preview.getValue(runnerWork).path("exportable").asBoolean())
            assertEquals("NO_CONVERSION", preview.getValue(plain).path("reason").asString())
            assertEquals("UNBOUND", preview.getValue(kept).path("reason").asString())
            assertEquals("UNBOUND", preview.getValue(other).path("reason").asString())
            // The file's credentials are gone once the session is reported.
            assertTrue(app.get(MihonImportStore::class.java).credentials(sessionId).isEmpty())
        }
    }

    @Test
    fun `refused and divergent credentials keep links pending until the ordinary authentication`() {
        app().use { app ->
            install(app, "test.kotlin", UPSTREAM)
            val runnerWork = catalogWork(app)
            val (readerId, cookie) = reader(app, "bia")
            val link = listOf(MihonTracking(3, 555, title = "Remote"))
            val works = listOf(work("/manga/9007199254740993", tracking = link))

            // An expired credential: refused by the provider, the selected link stays pending.
            val first = upload(app, "/mihon/personal", backup(works, kitsuToken = "expired"), cookie).tree().path("id").asString()
            waitFor(app, "/mihon/personal/$first", "REVIEW", cookie)
            val refused = call(app, "/mihon/personal/$first/credentials/kitsu/accept", "POST", cookie = cookie)
            assertEquals(
                "REJECTED",
                refused
                    .tree()
                    .path("credentials")
                    .path(0)
                    .path("state")
                    .asString(),
            )
            assertFalse(refused.body().contains("expired"))
            assertTrue(app.get(TrackerConnectionStore::class.java).connections(readerId).isEmpty())
            call(app, "/mihon/personal/$first/confirm", "POST", cookie = cookie)
            val report = waitFor(app, "/mihon/personal/$first", "REPORTED", cookie)
            assertEquals(
                "PENDING",
                report
                    .work(0)
                    .path("links")
                    .path(0)
                    .path("state")
                    .asString(),
            )
            assertTrue(app.get(MihonImportStore::class.java).credentials(first).isEmpty())

            // The ordinary authentication, then the pending link is created.
            val signedIn = call(app, "/me/trackers/kitsu/sign-in", "POST", """{"username":"bia","password":"kitsu-password"}""", cookie)
            assertEquals(200, signedIn.statusCode(), signedIn.body())
            val linked = call(app, "/mihon/personal/$first/links/apply", "POST", cookie = cookie).tree()
            assertEquals(
                "CREATED",
                linked
                    .work(0)
                    .path("links")
                    .path(0)
                    .path("state")
                    .asString(),
            )
            assertEquals(
                "555",
                app
                    .get(TrackerLinkStore::class.java)
                    .links(readerId, TrackerWorkKey.Library(runnerWork))
                    .single()
                    .remoteId,
            )

            // A credential of another Kitsu account: the existing connection is kept and the divergence shown.
            val second = upload(app, "/mihon/personal", backup(works, kitsuToken = "other"), cookie).tree().path("id").asString()
            waitFor(app, "/mihon/personal/$second", "REVIEW", cookie)
            val divergent = call(app, "/mihon/personal/$second/credentials/kitsu/validate", "POST", cookie = cookie).tree()
            assertEquals(
                "DIVERGENT",
                divergent
                    .path("credentials")
                    .path(0)
                    .path("state")
                    .asString(),
            )
            val kept = call(app, "/mihon/personal/$second/credentials/kitsu/accept", "POST", cookie = cookie).tree()
            assertEquals(
                "DIVERGENT",
                kept
                    .path("credentials")
                    .path(0)
                    .path("state")
                    .asString(),
            )
            assertEquals(listOf("77"), app.get(TrackerConnectionStore::class.java).connections(readerId).map { it.accountId })
            // Discarding the session deletes its credentials with it.
            assertEquals(204, call(app, "/mihon/personal/$second/discard", "POST", cookie = cookie).statusCode())
            assertTrue(app.get(MihonImportStore::class.java).credentials(second).isEmpty())
            assertEquals(null, app.get(MihonImportStore::class.java).session(second))
        }
    }

    @Test
    fun `curators import new works into the catalog with automatic inclusion and no personal data`() {
        app().use { app ->
            install(app, "test.kotlin", UPSTREAM)
            val (readerId, readerCookie) = reader(app, "ana")
            val (curatorId, curator) = reader(app, "cura", "curator")
            assertEquals(200, call(app, "/me/library/preferences", "PUT", """{"autoAdd":true}""", readerCookie).statusCode())
            // Server defaults and the reader's personal defaults, with a work that was already in the library.
            val serverCategories = app.components.library.categories
            val weekly = serverCategories.create("Semanal")
            val paused = serverCategories.create("Pausado")
            val existing = libraryWork(app, "other.source", "existing-work")
            serverCategories.assign(existing, setOf(paused.id))
            serverCategories.saveDefaults(setOf(weekly.id))
            val personalDefaults = app.get(PersonalLibraryStore::class.java)
            val reading = personalDefaults.createCategory(readerId, "Lendo")
            personalDefaults.setDefaultCategories(readerId, setOf(reading.id))
            // Curators never reach the general installation endpoint.
            assertEquals(403, call(app, "/source-installations", "POST", """{"offerId":"x","catalogRevision":1}""", curator).statusCode())

            val file =
                backup(
                    listOf(
                        work(
                            "/manga/9007199254740993",
                            MihonChapter("/chapter/chapter-1", "Capítulo 1", read = true, chapterNumber = 1f),
                            tracking = listOf(MihonTracking(3, 555)),
                        ),
                        work("/manga/missing-work"),
                    ),
                    kitsuToken = "good",
                )
            Files.writeString(control, """{"chapterCount":3,"missingMangaIds":["missing-work"]}""")
            val started = upload(app, "/mihon/server", file, curator)
            assertEquals(201, started.statusCode(), started.body())
            val sessionId = started.tree().path("id").asString()
            val review = waitFor(app, "/mihon/server/$sessionId", "REVIEW", curator)
            assertEquals("MATCHED", review.work(0).path("state").asString())
            assertTrue(
                review
                    .work(0)
                    .path("target")
                    .path("libraryId")
                    .isNull,
            )
            assertEquals(0, review.path("credentials").size())
            assertEquals(0, review.work(0).path("chapters").asInt())
            assertEquals(0, review.work(0).path("links").size())
            assertEquals(1, review.path("ignored").path("personalData").asInt())
            assertTrue(app.get(MihonImportStore::class.java).credentials(sessionId).isEmpty())
            assertEquals(403, call(app, "/mihon/server/$sessionId/offers/not-offered/install", "POST", cookie = curator).statusCode())
            // The source does not find the second converted work: it waits for a manual choice with the reason.
            assertEquals("PENDING", review.work(1).path("state").asString())
            assertEquals("NOT_FOUND", review.work(1).path("reason").asString())
            assertEquals(409, call(app, "/mihon/server/$sessionId/confirm", "POST", cookie = curator).statusCode())
            // The curator searches an installed source and chooses the equivalent work.
            assertEquals(200, call(app, "/catalog/test.kotlin/search", "POST", """{"query":"Wire"}""", curator).statusCode())
            val chosen =
                call(
                    app,
                    "/mihon/server/$sessionId/works/1/target",
                    "POST",
                    """{"sourceId":"test.kotlin","mangaId":"9007199254740993"}""",
                    curator,
                ).tree()
            assertEquals("MATCHED", chosen.work(1).path("state").asString())
            assertTrue(chosen.work(1).path("manual").asBoolean())

            assertEquals(200, call(app, "/mihon/server/$sessionId/confirm", "POST", cookie = curator).statusCode())
            val report = waitFor(app, "/mihon/server/$sessionId", "REPORTED", curator)
            assertEquals("APPLIED", report.work(0).path("state").asString(), report.work(0).toString())
            assertTrue(
                report
                    .work(0)
                    .path("result")
                    .path("admitted")
                    .asBoolean(),
            )
            val libraryId =
                report
                    .work(0)
                    .path("target")
                    .path("libraryId")
                    .asString()
            assertEquals(
                libraryId,
                call(app, "/library/test.kotlin/9007199254740993", cookie = curator)
                    .tree()
                    .path("manga")
                    .path("libraryId")
                    .asString(),
            )
            // The ordinary admission copies the source's NSFW declaration, as every admission does.
            assertEquals(
                "NO",
                call(app, "/library/entries/$libraryId", cookie = curator)
                    .tree()
                    .path("manga")
                    .path("nsfwClassification")
                    .asString(),
            )
            // The ordinary admission includes the work for the account that chose automatic inclusion only.
            val personal = app.get(PersonalLibraryStore::class.java)
            assertTrue(personal.contains(readerId, libraryId))
            assertFalse(personal.contains(curatorId, libraryId))
            // The new work takes the server defaults, and the automatic link the reader's defaults; the work
            // that was already in the library keeps its own categories.
            assertEquals(setOf(weekly.id), serverCategories.categoriesOf(libraryId))
            assertEquals(setOf(paused.id), serverCategories.categoriesOf(existing))
            assertEquals(setOf(reading.id), personal.memberships(readerId)[libraryId])
            // No personal data of the file reached any account.
            val progress = app.get(ReadingProgressStore::class.java)
            assertTrue(progress.work(curatorId, "test.kotlin", "9007199254740993").isEmpty())
            assertTrue(progress.work(readerId, "test.kotlin", "9007199254740993").isEmpty())
            assertTrue(app.get(TrackerConnectionStore::class.java).connections(curatorId).isEmpty())
        }
    }

    @Test
    fun `a server import names only the works it admits and the export carries the names to another server`() {
        fun export(
            app: TestServer,
            cookie: String,
        ): ByteArray =
            http
                .send(
                    HttpRequest.newBuilder(URI("${app.base}/api/mihon/export/file")).header("Cookie", cookie).build(),
                    HttpResponse.BodyHandlers.ofByteArray(),
                ).body()

        fun imported(
            app: TestServer,
            kind: String,
            file: ByteArray,
            cookie: String,
        ): JsonNode {
            val started = upload(app, "/mihon/$kind", file, cookie)
            assertEquals(201, started.statusCode(), started.body())
            val path = "/mihon/$kind/${started.tree().path("id").asString()}"
            waitFor(app, path, "REVIEW", cookie)
            assertEquals(200, call(app, "$path/confirm", "POST", cookie = cookie).statusCode())
            return waitFor(app, path, "REPORTED", cookie)
        }
        Files.writeString(control, """{"chapterCount":3,"alternateTitles":["From the source"],"description":"Source text"}""")
        val exported =
            app().use { app ->
                install(app, "test.kotlin", UPSTREAM)
                val (_, curator) = reader(app, "names", "curator")
                val named =
                    work("/manga/9007199254740993")
                        .copy(
                            customTitle = "Meu nome",
                            customDescription = "Minha descrição",
                            alternativeTitles = listOf("Outro nome", "OUTRO NOME"),
                        )
                val report = imported(app, "server", backup(listOf(named)), curator)
                assertTrue(report.path("ignored").path("workNames").isMissingNode)
                val libraryId =
                    report
                        .work(0)
                        .path("target")
                        .path("libraryId")
                        .asString()

                fun details() = call(app, "/library/entries/$libraryId", cookie = curator).tree()
                val first = details()
                assertEquals("Meu nome", first.path("manga").path("title").asString())
                assertEquals("Minha descrição", first.path("manga").path("description").asString())
                assertEquals("Wire round trip", first.path("metadata").path("sourceTitle").asString())
                assertEquals(
                    setOf("Wire round trip", "From the source", "Outro nome"),
                    first.path("alternativeTitles").map { it.asString() }.toSet(),
                )

                // The same file again: the work is already in the library, so nothing changes and it is counted.
                val again = imported(app, "server", backup(listOf(named.copy(customTitle = "Outra coisa"))), curator)
                assertEquals(1, again.path("ignored").path("workNames").asInt())
                assertEquals(first.toString(), details().toString())
                // A personal import never touches the server's work.
                val personal = imported(app, "personal", backup(listOf(named.copy(customTitle = "Outra coisa"))), curator)
                assertEquals(1, personal.path("ignored").path("workNames").asInt())
                assertEquals(first.toString(), details().toString())

                // The catalog of the review finds the work by any of its names.
                val found = call(app, "/mihon/personal/catalog?query=FROM%20the", cookie = curator).tree()
                assertEquals(libraryId, found.path(0).path("libraryId").asString())
                export(app, curator)
            }
        val written = codec.read(ByteArrayInputStream(exported), 10_000_000).works.single()
        assertEquals("Meu nome", written.title)
        assertEquals("Meu nome", written.customTitle)
        assertEquals("Minha descrição", written.description)
        assertEquals("Minha descrição", written.customDescription)

        val second = Files.createDirectories(directory.resolve("second"))
        directory = second
        app().use { app ->
            install(app, "test.kotlin", UPSTREAM)
            val (_, curator) = reader(app, "names", "curator")
            val report = imported(app, "server", exported, curator)
            val details =
                call(
                    app,
                    "/library/entries/${report.work(0).path("target").path("libraryId").asString()}",
                    cookie = curator,
                ).tree()
            assertEquals("Meu nome", details.path("manga").path("title").asString())
            assertEquals("Minha descrição", details.path("manga").path("description").asString())
            assertEquals(
                setOf("Wire round trip", "From the source", "Outro nome"),
                details.path("alternativeTitles").map { it.asString() }.toSet(),
            )
        }
    }

    @Test
    fun `cancelling online analysis aborts the runner operation in both libraries and releases the queue`() {
        val stats = directory.resolve("identity-calls.json")
        val held = "/manga/hold-first"
        val next = "/manga/hold-next"
        val file = backup(listOf(work(held), work(next)), kitsuToken = "good")
        Files.writeString(control, """{"chapterCount":3,"holdIdentityUrls":["$held","$next"]}""")
        app().use { app ->
            install(app, "test.kotlin", UPSTREAM, "online", stats = stats)
            val (_, personal) = reader(app, "ana")
            val (_, other) = reader(app, "bia")
            val (_, curator) = reader(app, "curador", "curator")
            val store = app.get(MihonImportStore::class.java)

            for ((index, flow) in listOf("personal" to personal, "server" to curator).withIndex()) {
                val (kind, cookie) = flow
                val path = "/mihon/$kind"
                val started = upload(app, path, file, cookie)
                assertEquals(201, started.statusCode(), started.body())
                val id = started.tree().path("id").asString()
                val cancel = "$path/$id/discard?analysisOnly=true"
                waitForCalls(stats, "identitiesHeld", index + 1)

                if (kind == "personal") {
                    assertEquals(1, store.credentials(id).size)
                    assertEquals(404, call(app, cancel, "POST", cookie = other).statusCode())
                } else {
                    assertEquals(403, call(app, cancel, "POST", cookie = personal).statusCode())
                }
                assertEquals("CONVERTING", call(app, "$path/$id", cookie = cookie).tree().path("state").asString())

                val queued = upload(app, "/mihon/personal", file, other)
                assertEquals(201, queued.statusCode(), queued.body())
                val queuedId = queued.tree().path("id").asString()
                assertEquals(204, call(app, "/mihon/personal/$queuedId/discard?analysisOnly=true", "POST", cookie = other).statusCode())

                assertEquals(204, call(app, cancel, "POST", cookie = cookie).statusCode())
                waitForCalls(stats, "identitiesCancelled", index + 1)
                assertEquals(404, call(app, "$path/$id", cookie = cookie).statusCode())
                assertTrue(store.works(id).isEmpty())
                assertTrue(store.credentials(id).isEmpty())
                assertEquals(204, call(app, "$path/current", cookie = cookie).statusCode())
                assertEquals(204, call(app, "/mihon/personal/current", cookie = other).statusCode())

                val replacement = upload(app, path, backup(emptyList()), cookie)
                assertEquals(201, replacement.statusCode(), replacement.body())
                val replacementPath = "$path/${replacement.tree().path("id").asString()}"
                waitFor(app, replacementPath, "REVIEW", cookie)
                assertEquals(204, call(app, "$replacementPath/discard?analysisOnly=true", "POST", cookie = cookie).statusCode())
                assertEquals(index + 1, json.readTree(Files.readString(stats)).path("identitiesHeld").asInt())
            }
            assertTrue(app.get(LibraryRepository::class.java).library().isEmpty())
        }
        app().use { app ->
            val personal = TestSessions.signIn("${app.base}/api", "/auth/login", "ana", "ana-password")
            val curator = TestSessions.signIn("${app.base}/api", "/auth/login", "curador", "curador-password")
            assertEquals(204, call(app, "/mihon/personal/current", cookie = personal).statusCode())
            assertEquals(204, call(app, "/mihon/server/current", cookie = curator).statusCode())
        }
    }

    @Test
    fun `cancelling analysis cannot discard a confirmed import or its report`() {
        val stats = directory.resolve("identity-calls.json")
        val held = "/manga/hold-first"
        Files.writeString(control, """{"holdIdentityUrls":["$held"]}""")
        app().use { app ->
            install(app, "test.kotlin", UPSTREAM, "online", stats = stats)
            val (_, reader) = reader(app, "ana")
            val curator = TestSessions.cookie(app)
            val uploaded = upload(app, "/mihon/personal", backup(emptyList()), reader)
            val path = "/mihon/personal/${uploaded.tree().path("id").asString()}"
            waitFor(app, path, "REVIEW", reader)

            val blocker = upload(app, "/mihon/server", backup(listOf(work(held))), curator)
            val blockerPath = "/mihon/server/${blocker.tree().path("id").asString()}"
            waitForCalls(stats, "identitiesHeld", 1)

            val confirmed = call(app, "$path/confirm", "POST", cookie = reader)
            assertEquals(200, confirmed.statusCode(), confirmed.body())
            assertEquals("APPLYING", confirmed.tree().path("state").asString())
            val cancel = "$path/discard?analysisOnly=true"
            assertEquals(409, call(app, cancel, "POST", cookie = reader).statusCode())

            assertEquals(204, call(app, "$blockerPath/discard?analysisOnly=true", "POST", cookie = curator).statusCode())
            waitFor(app, path, "REPORTED", reader)
            assertEquals(409, call(app, cancel, "POST", cookie = reader).statusCode())
            assertEquals("REPORTED", call(app, path, cookie = reader).tree().path("state").asString())
            assertEquals(204, call(app, "$path/discard", "POST", cookie = reader).statusCode())
        }
    }

    @Test
    fun `an online source converts each work in the background and the review continues after a restart`() {
        val firstSession: String
        app().use { app ->
            install(app, "test.kotlin", UPSTREAM, "online")
            val runnerWork = catalogWork(app)
            val (_, cookie) = reader(app, "ana")
            val file = backup((0 until 3).map { work(if (it == 0) "/manga/9007199254740993" else "/manga/other-$it") })
            firstSession = upload(app, "/mihon/personal", file, cookie).tree().path("id").asString()
            val review = waitFor(app, "/mihon/personal/$firstSession", "REVIEW", cookie)
            assertEquals(
                runnerWork,
                review
                    .work(0)
                    .path("target")
                    .path("libraryId")
                    .asString(),
            )
            assertEquals("NOT_IN_CATALOG", review.work(1).path("reason").asString())
        }
        // The same business directory after a restart: the session is where it stopped.
        app().use { app ->
            val cookie = TestSessions.signIn("${app.base}/api", "/auth/login", "ana", "ana-password")
            val resumed = call(app, "/mihon/personal/current", cookie = cookie).tree()
            assertEquals(firstSession, resumed.path("id").asString())
            assertEquals("REVIEW", resumed.path("state").asString())
            assertEquals("MATCHED", resumed.work(0).path("state").asString())
        }
    }

    @Test
    fun `works of the primary and of an accepted upstream ID convert with the same source selected`() {
        app().use { app ->
            install(app, "test.kotlin", UPSTREAM, accepted = listOf(LEGACY))
            val (_, curator) = reader(app, "cura", "curator")
            val file =
                backup(
                    listOf(work("/manga/9007199254740993"), work("/manga/legacy-work", source = LEGACY)),
                    sources = listOf(MihonSource(UPSTREAM, "Fixture"), MihonSource(LEGACY, "Fixture (old)")),
                )
            val sessionId = upload(app, "/mihon/server", file, curator).tree().path("id").asString()
            val review = waitFor(app, "/mihon/server/$sessionId", "REVIEW", curator)
            for (source in review.path("sources")) {
                assertEquals("MATCHED", source.path("state").asString(), source.toString())
                assertEquals("test.kotlin", source.path("sourceId").asString())
            }
            assertEquals(
                setOf(UPSTREAM.toString(), LEGACY.toString()),
                review.path("sources").map { it.path("upstreamId").asString() }.toSet(),
            )
            for (key in 0..1) {
                assertEquals("MATCHED", review.work(key).path("state").asString(), review.work(key).toString())
                assertEquals(
                    "test.kotlin",
                    review
                        .work(key)
                        .path("target")
                        .path("sourceId")
                        .asString(),
                )
            }
            assertEquals(
                "legacy-work",
                review
                    .work(1)
                    .path("target")
                    .path("mangaId")
                    .asString(),
            )
        }
    }

    @Test
    fun `a primary ID of one source and an accepted ID of another are ambiguous`() {
        app().use { app ->
            install(app, "first.source", UPSTREAM)
            install(app, "second.source", PLAIN, accepted = listOf(UPSTREAM))
            val (_, cookie) = reader(app, "ana")
            val sessionId = upload(app, "/mihon/personal", backup(listOf(work("/manga/1"))), cookie).tree().path("id").asString()
            val review = waitFor(app, "/mihon/personal/$sessionId", "REVIEW", cookie)
            val source = review.path("sources").path(0)
            assertEquals("AMBIGUOUS", source.path("state").asString())
            assertEquals(setOf("first.source", "second.source"), source.path("candidates").map { it.asString() }.toSet())
            assertEquals("AMBIGUOUS_SOURCE", review.work(0).path("reason").asString())
        }
    }

    @Test
    fun `an original source exports with its first accepted ID and a source without any ID is listed first`() {
        app().use { app ->
            install(app, "test.kotlin", null, accepted = listOf(LEGACY, UPSTREAM))
            install(app, "bare.source", null)
            val runnerWork = catalogWork(app)
            val bare = libraryWork(app, "bare.source", "bare-work")
            val (readerId, cookie) = reader(app, "ana")
            app.get(PersonalLibraryStore::class.java).add(readerId, setOf(runnerWork, bare))

            val preview = call(app, "/mihon/export", cookie = cookie).tree()
            val byWork = preview.associateBy { it.path("libraryId").asString() }
            assertTrue(byWork.getValue(runnerWork).path("exportable").asBoolean(), preview.toString())
            assertFalse(byWork.getValue(bare).path("exportable").asBoolean())
            assertEquals("NO_UPSTREAM_ID", byWork.getValue(bare).path("reason").asString())

            val exported =
                http.send(
                    HttpRequest.newBuilder(URI("${app.base}/api/mihon/export/file")).header("Cookie", cookie).build(),
                    HttpResponse.BodyHandlers.ofByteArray(),
                )
            assertEquals(200, exported.statusCode())
            val back = codec.read(ByteArrayInputStream(exported.body()), 10_000_000)
            val work = back.works.single()
            assertEquals(LEGACY, work.source)
            assertEquals("/manga/9007199254740993", work.url)
            assertEquals(listOf(LEGACY), back.sources.map { it.sourceId })
            assertEquals("Kotlin consumer fixture", back.sources.single().name)
        }
    }

    private companion object {
        const val UPSTREAM = 4242L
        const val PLAIN = 5151L
        const val LEGACY = 4141L
    }
}
