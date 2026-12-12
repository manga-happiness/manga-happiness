package app.mangahappiness.server.routes.backups

import app.mangahappiness.application.models.AdoptionOutcome
import app.mangahappiness.application.models.StagedImportItem
import app.mangahappiness.application.models.WebhookDraft
import app.mangahappiness.application.repositories.LibraryRepository
import app.mangahappiness.application.services.PersonalLibraryService
import app.mangahappiness.application.services.ReadingProgressService
import app.mangahappiness.application.services.SourceLifecycleService
import app.mangahappiness.application.services.TrackerClientService
import app.mangahappiness.application.services.WebhookService
import app.mangahappiness.application.stores.ChapterOutputReader
import app.mangahappiness.application.stores.DownloadedChapterStore
import app.mangahappiness.application.stores.QueueStore
import app.mangahappiness.application.stores.ReadingHistoryStore
import app.mangahappiness.application.stores.ReadingProgressStore
import app.mangahappiness.application.stores.SettingsStore
import app.mangahappiness.application.stores.TrackerClientStore
import app.mangahappiness.domain.models.backup.BackupGroup
import app.mangahappiness.domain.models.backup.BackupSettings
import app.mangahappiness.domain.models.download.DownloadJob
import app.mangahappiness.domain.models.download.DownloadOrigin
import app.mangahappiness.domain.models.download.JobOrigin
import app.mangahappiness.domain.models.download.JobStatus
import app.mangahappiness.domain.models.progress.ChapterIdentity
import app.mangahappiness.domain.models.source.SourceReference
import app.mangahappiness.domain.models.webhook.WebhookEvent
import app.mangahappiness.domain.models.webhook.WebhookHeader
import app.mangahappiness.domain.models.webhook.WebhookMethod
import app.mangahappiness.server.testing.JsonNode
import app.mangahappiness.server.testing.TestImages
import app.mangahappiness.server.testing.TestJson
import app.mangahappiness.server.testing.TestProcesses
import app.mangahappiness.server.testing.TestServer
import app.mangahappiness.server.testing.TestSessions
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import org.junit.jupiter.api.io.TempDir
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.file.Files
import java.nio.file.Path
import java.time.Duration
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Backups and restores across real installations: the controlled runner and repository fixture
 * serve the sources, the backend installs them, and the restore swaps the database at the next start.
 */
@Timeout(600)
class RestoreEndToEndTest {
    @TempDir lateinit var directory: Path
    private val http = HttpClient.newHttpClient()
    private val upstream = "18446744073709551615"

    /** Another 32-byte key: the destination of a restore between installations. */
    private val otherKey = "IB8eHRwbGhkYFxYVFBMSERAPDg0MCwoJCAcGBQQDAgE="

    /** The controlled repository fixture (a private index needing `Bearer repo-token`); the backend runs its packages with the real runner. */
    private inner class Runner : AutoCloseable {
        val control: Path = directory.resolve("control.json")
        private val process: Process
        val privateIndex: String
        val publicIndex: String

        init {
            publish(
                """{"sources":[{"id":"test.package","version":"1.0.0"},{"id":"second.source","version":"1.0.0"},{"id":"third.source","version":"1.0.0"}]}""",
            )
            val root = Path.of(System.getProperty("manga.project.root"))
            process =
                ProcessBuilder("node", root.resolve("packages/extractor-runner/test/kotlin-packages-fixture.mjs").toString())
                    .directory(root.toFile())
                    .redirectErrorStream(true)
                    .also {
                        it.environment()["MANGA_PACKAGE_CONTROL"] = control.toString()
                        it.environment()["MANGA_PACKAGE_IMAGES"] = "true"
                        it.environment()["MANGA_REPOSITORY_TEST_TOKEN"] = "repo-token"
                    }.start()
            val reader = process.inputStream.bufferedReader()
            val deadline = System.nanoTime() + Duration.ofSeconds(30).toNanos()
            while (!reader.ready()) {
                check(process.isAlive && System.nanoTime() < deadline) { "The runner fixture did not start" }
                Thread.sleep(10)
            }
            val startup = TestJson.readTree(reader.readLine())
            privateIndex = startup.path("indexUrl").asString()
            publicIndex = privateIndex.replace("/private/index.json", "/index.json")
        }

        fun publish(text: String) {
            Files.writeString(control, text)
        }

        fun properties(extra: Map<String, String> = emptyMap()) =
            mapOf(
                "manga.restore.exit-on-apply" to "false",
                "manga.allow-local-distribution" to "true",
                "manga.distribution-file-root" to directory.toString(),
            ) + extra

        override fun close() = TestProcesses.stop(process, "\n")
    }

    private class Client(
        val app: TestServer,
        val cookie: String,
        private val http: HttpClient,
    ) {
        fun response(
            path: String,
            method: String = "GET",
            body: String? = null,
        ): HttpResponse<String> {
            val builder =
                HttpRequest
                    .newBuilder(URI("${app.base}/api$path"))
                    .timeout(Duration.ofSeconds(120))
                    .header("Cookie", cookie)
            if (body != null) builder.header("Content-Type", "application/json")
            builder.method(method, body?.let(HttpRequest.BodyPublishers::ofString) ?: HttpRequest.BodyPublishers.noBody())
            return http.send(builder.build(), HttpResponse.BodyHandlers.ofString())
        }

        fun call(
            path: String,
            method: String = "GET",
            body: String? = null,
        ): JsonNode {
            val result = response(path, method, body)
            check(result.statusCode() in 200..299) { "${result.statusCode()} $method $path ${result.body()}" }
            return if (result.body().isBlank()) TestJson.readTree("{}") else TestJson.readTree(result.body())
        }

        fun upload(file: ByteArray): HttpResponse<String> =
            http.send(
                HttpRequest
                    .newBuilder(URI("${app.base}/api/restore/file"))
                    .header("Cookie", cookie)
                    .header("Content-Type", "application/octet-stream")
                    .PUT(HttpRequest.BodyPublishers.ofByteArray(file))
                    .build(),
                HttpResponse.BodyHandlers.ofString(),
            )

        fun session(): JsonNode = call("/restore").path("session")

        /** Installs [sources] from repository [index] (with [headers]) and waits until they are ready. */
        fun install(
            index: String,
            sources: List<String>,
            headers: String = "[]",
        ) {
            val repository = call("/source-repositories", "POST", """{"url":"$index","headers":$headers}""").path("id").asString()
            call("/source-repositories/$repository/refresh", "POST")
            val offers = call("/source-catalog")
            sources.forEach { sourceId ->
                val offer = offers.first { it.path("repositoryId").asString() == repository && it.path("sourceId").asString() == sourceId }
                call(
                    "/source-installations",
                    "POST",
                    """{"offerId":"${offer.path(
                        "id",
                    ).asString()}","catalogRevision":${offer.path("catalogRevision").asLong()},"operationId":"install-$sourceId"}""",
                )
            }
            sources.forEach(::awaitReady)
        }

        fun awaitReady(sourceId: String) {
            val lifecycle = app.get(SourceLifecycleService::class.java)
            repeat(400) {
                lifecycle.reconcile()
                val value = call("/source-installations").firstOrNull { it.path("sourceId").asString() == sourceId }
                if (value?.path("status")?.asString() == "READY") return
                Thread.sleep(25)
            }
            error("$sourceId did not become ready")
        }

        /** Adds the fixture work of [sourceId] to the server library and returns its library id. */
        fun admit(sourceId: String): String {
            call("/catalog/$sourceId/search", "POST", """{"query":"Title"}""")
            return call("/library/$sourceId/18446744073709551615", "PUT").path("manga").path("libraryId").asString()
        }

        /** Waits until every source of the restore session left the installing state. */
        fun awaitInstalls(): JsonNode {
            val lifecycle = app.get(SourceLifecycleService::class.java)
            repeat(400) {
                lifecycle.reconcile()
                val session = session()
                if (session.path("sources").none { it.path("state").asString() == "INSTALLING" }) return session
                Thread.sleep(25)
            }
            error("Restore installations did not finish")
        }
    }

    private fun client(app: TestServer) = Client(app, TestSessions.cookie(app), http)

    /** A CBZ with one real PNG, staged as an import session, for the import pipeline. */
    private fun stage(app: TestServer): Pair<String, StagedImportItem> {
        val png = TestImages.png(8, 12)
        val session = UUID.randomUUID().toString()
        val folder =
            app.components.imports.files
                .uploadFolder(session)
        ZipOutputStream(Files.newOutputStream(folder.resolve("chapter.cbz"))).use { zip ->
            zip.putNextEntry(ZipEntry("001.png"))
            zip.write(png)
            zip.closeEntry()
        }
        return session to
            app.components.imports.files
                .items(session)
                .single()
    }

    /** A completed download of [chapterId] of work [libraryId]: recorded as a job, or only its output files. */
    private fun download(
        app: TestServer,
        libraryId: String,
        chapterId: String,
        record: Boolean,
    ): String {
        val entry = checkNotNull(app.get(LibraryRepository::class.java).entryById(libraryId))
        val chapter = entry.chapters.first { it.chapter.reference.id == chapterId }
        val (session, item) = stage(app)
        val jobId = UUID.randomUUID().toString()
        if (record) {
            val outcome =
                app.components.imports.adoption
                    .adopt(entry, chapter, session, item, jobId, replace = false)
            assertTrue(outcome is AdoptionOutcome.Imported, outcome.toString())
        } else {
            val time = System.currentTimeMillis()
            app.components.imports.outputAdoption.adopt(
                DownloadJob(
                    id = jobId,
                    sourceId = chapter.chapter.reference.sourceId,
                    mangaId = chapter.chapter.mangaId,
                    chapterId = chapterId,
                    mangaTitle = entry.snapshot.details.manga.title,
                    chapterName = chapter.chapter.name,
                    chapterReference = chapter.chapter.reference,
                    options =
                        app.components.persistence
                            .component(SettingsStore::class.java)
                            .settings()
                            .outputOptions(),
                    status = JobStatus.COMPLETED,
                    createdAt = time,
                    updatedAt = time,
                    libraryId = libraryId,
                    chapterNumber = "2",
                    chapterKey = chapter.key,
                ),
                session,
                item,
            )
        }
        app.components.imports.files
            .discard(session)
        return jobId
    }

    private fun outputs(app: TestServer): Map<String, Path> {
        val library = Path.of(app.components.settings.string("manga.download-directory", ""), "library")
        if (!Files.isDirectory(library)) return emptyMap()
        return Files
            .walk(library, 2)
            .use { paths ->
                paths.filter { it.fileName.toString().startsWith("chapter-") }.toList()
            }.associateBy {
                it.fileName
                    .toString()
                    .removeSuffix(".cbz")
                    .takeLast(36)
            }
    }

    private fun copyTree(
        from: Path,
        to: Path,
    ) {
        if (!Files.exists(from)) return
        Files.walk(from).use { paths ->
            paths.forEach { path ->
                val target = to.resolve(from.relativize(path).toString())
                if (Files.isDirectory(path)) Files.createDirectories(target) else Files.copy(path, target)
            }
        }
    }

    @Test
    fun `a full password backup restores into another installation with another key, keeping copied downloads, and can be undone`() {
        Runner().use { runner ->
            val source = directory.resolve("a")
            val backup: ByteArray
            val ids: Map<String, String>
            TestServer.start(source, properties = runner.properties()).use { app ->
                val admin = client(app)
                admin.install(
                    runner.privateIndex,
                    listOf("test.package", "second.source", "third.source"),
                    """[{"name":"Authorization","value":"Bearer repo-token"}]""",
                )
                val l1 = admin.admit("test.package")
                val l2 = admin.admit("second.source")
                val l3 = admin.admit("third.source")
                val adminId = admin.call("/me").path("id").asString()
                admin.call("/users", "POST", """{"username":"bia","password":"bia-password","role":"reader"}""")
                val bia = Client(app, TestSessions.signIn("${app.base}/api", "/auth/login", "bia", "bia-password"), http)
                val biaId = bia.call("/me").path("id").asString()

                // Two personal collections with their own categories, and bia's automatic inclusion.
                val personal = app.get(PersonalLibraryService::class.java)
                personal.add(adminId, setOf(l1))
                personal.assign(adminId, l1, setOf(personal.createCategory(adminId, "Favoritas").id))
                personal.add(biaId, setOf(l1, l2))
                personal.assign(biaId, l2, setOf(personal.createCategory(biaId, "Depois").id))
                personal.setAutoAdd(biaId, true)

                // Reading progress on the work that will change source, one chapter with no match in the new source.
                val progress = app.get(ReadingProgressService::class.java)
                val firstChapter = ChapterIdentity("test.package", upstream, "chapter-1")
                progress.complete(adminId, firstChapter, 0)
                listOf(
                    "chapter-1",
                    "chapter-2",
                ).forEach { progress.mark(adminId, ChapterIdentity("test.package", upstream, it), read = true) }
                progress.mark(adminId, ChapterIdentity("test.package", upstream, "chapter-gone"), read = true)

                app.get(WebhookService::class.java).create(
                    adminId,
                    WebhookDraft(
                        "Avisos",
                        true,
                        WebhookMethod.POST,
                        "https://hooks.example/a",
                        listOf(WebhookHeader("X-Token", "webhook-secret")),
                        null,
                        setOf(WebhookEvent.DOWNLOAD_FINISHED),
                    ),
                )
                app.get(TrackerClientService::class.java).save("myanimelist", "mal-client", "mal-secret", false)

                val d1 = download(app, l1, "chapter-1", record = true)
                val d2 = download(app, l3, "chapter-1", record = true)
                val d3 = download(app, l3, "chapter-2", record = false)
                val d4 = download(app, l2, "chapter-1", record = true)
                ids =
                    mapOf(
                        "l1" to l1,
                        "l2" to l2,
                        "l3" to l3,
                        "d1" to d1,
                        "d2" to d2,
                        "d3" to d3,
                        "d4" to d4,
                        "admin" to adminId,
                        "bia" to biaId,
                    )

                // The schedule password is a secret too; it travels with the secrets group.
                admin.call("/backups/password", "PUT", """{"password":"senha do agendamento"}""")
                val all = BackupGroup.entries.joinToString(",") { "\"${it.id}\"" }
                val created = admin.call("/backups", "POST", """{"groups":[$all],"password":"senha do backup"}""")
                assertTrue(created.path("encrypted").asBoolean())
                backup =
                    Files.readAllBytes(
                        app.components.backups.directory
                            .resolve(created.path("id").asString()),
                    )
            }

            // A new installation with another key; the downloads were copied with the data.
            val target = directory.resolve("b")
            copyTree(source.resolve("downloads").resolve("library"), target.resolve("downloads").resolve("library"))
            val beforeCookie: String
            TestServer.start(target, properties = runner.properties(mapOf("manga.secrets-key" to otherKey))).use { app ->
                val admin = client(app)
                beforeCookie = admin.cookie
                admin.call("/restore", "POST", """{"keepDownloads":true}""")
                assertEquals(200, admin.upload(backup).statusCode())
                val opened = admin.call("/restore/open", "POST", """{"password":"senha do backup"}""").path("session")
                assertEquals("ANALYSIS", opened.path("step").asString())
                assertEquals(2L, opened.path("counts").path("users").asLong())
                assertEquals(3, opened.path("works").size())
                assertEquals(0, opened.path("pending").size(), "every secret is in the backup")

                val reviewed = admin.call("/restore/sources/review", "POST").path("session").path("sources")
                assertEquals(setOf("1.0.0"), reviewed.map { it.path("offeredVersion").asString() }.toSet())
                assertTrue(
                    app.get(SourceLifecycleService::class.java).installations().isEmpty(),
                    "nothing is installed before the confirmation",
                )
                admin.call("/restore/sources/install", "POST", """{"sourceIds":["test.package","second.source","third.source"]}""")
                val installed = admin.awaitInstalls()
                assertEquals(
                    setOf("INSTALLED"),
                    installed.path("sources").map { it.path("state").asString() }.toSet(),
                    installed.toString(),
                )
                assertEquals("WORKS", installed.path("step").asString(), "with every source installed the step goes on by itself")

                admin.call("/restore/works/${ids["l2"]}", "PUT", """{"selected":false}""")
                admin.call("/catalog/second.source/search", "POST", """{"query":"Title"}""")
                val replaced =
                    admin.call(
                        "/restore/works/${ids["l1"]}/source",
                        "POST",
                        """{"sourceId":"second.source","mangaId":"$upstream"}""",
                    )
                val l1 = replaced.path("session").path("works").first { it.path("libraryId").asString() == ids["l1"] }
                assertEquals("second.source", l1.path("targetSourceId").asString())

                val downloads = admin.call("/restore/works/done", "POST").path("session")
                assertEquals("DOWNLOADS", downloads.path("step").asString())
                val states = downloads.path("outputs").associate { it.path("jobId").asString() to it }
                assertEquals("PENDING", states.getValue(ids.getValue("d1")).path("state").asString())
                assertEquals("SOURCE_CHANGED", states.getValue(ids.getValue("d1")).path("reason").asString())
                assertEquals("chapter-1", states.getValue(ids.getValue("d1")).path("suggestedChapterId").asString())
                assertEquals("LINKED", states.getValue(ids.getValue("d2")).path("state").asString())
                assertEquals("ADOPTED", states.getValue(ids.getValue("d3")).path("state").asString())
                assertEquals("WORK_UNSELECTED", states.getValue(ids.getValue("d4")).path("reason").asString())

                admin.call("/restore/downloads/accept-suggestions", "POST")
                val confirm = admin.call("/restore/downloads/done", "POST").path("session")
                assertEquals("CONFIRM", confirm.path("step").asString())
                assertEquals(1, confirm.path("deletions").asInt(), "the output without a link is the one deleted")
                assertEquals(
                    "APPLYING",
                    admin
                        .call("/restore/apply", "POST")
                        .path("session")
                        .path("step")
                        .asString(),
                )
            }

            TestServer.start(target, properties = runner.properties(mapOf("manga.secrets-key" to otherKey))).use { app ->
                val stale = Client(app, beforeCookie, http)
                assertEquals(401, stale.response("/me").statusCode(), "every session ended")
                val admin = Client(app, TestSessions.signIn("${app.base}/api", "/auth/login", "admin", TestSessions.PASSWORD), http)
                val restore = admin.call("/restore")
                val report = restore.path("report")
                assertEquals(3, report.path("sourcesInstalled").size())
                assertEquals(1, report.path("worksSkipped").size())
                val unmatched = report.path("unmatchedProgress").map { it.asString() }
                assertEquals(1, unmatched.size, unmatched.toString())
                assertTrue(unmatched.single().endsWith(": chapter-gone"), unmatched.toString())
                assertEquals(3, report.path("downloadsLinked").asInt())
                assertEquals(1, report.path("downloadsDeleted").asInt())
                assertEquals("REPORT", restore.path("session").path("step").asString())
                assertTrue(restore.path("undoAvailable").asBoolean())

                // The library: the unchecked work is gone, the moved one keeps its id on the new source.
                val library = app.get(LibraryRepository::class.java)
                assertNull(library.entryById(ids.getValue("l2")))
                assertEquals("second.source", library.entryById(ids.getValue("l1"))?.binding?.sourceId)
                assertNotNull(library.entryById(ids.getValue("l3")))

                // Progress followed the canonical numbers to the new source.
                val stored = app.get(ReadingProgressStore::class.java)
                listOf("chapter-1", "chapter-2").forEach {
                    assertNotNull(stored.chapter(ids.getValue("admin"), ChapterIdentity("second.source", upstream, it)), it)
                    assertNull(stored.chapter(ids.getValue("admin"), ChapterIdentity("test.package", upstream, it)), it)
                }
                assertEquals(
                    ChapterIdentity("second.source", upstream, "chapter-1"),
                    app.get<ReadingHistoryStore>().entry(ids.getValue("admin"), ids.getValue("l1"))?.chapter,
                )

                // Personal collections: each account keeps its own; links of the unchecked work are gone.
                val personal = app.get(PersonalLibraryService::class.java)
                assertEquals(listOf(ids["l1"]), personal.works(ids.getValue("admin")).map { it.libraryId })
                assertEquals(listOf("Favoritas"), personal.categories(ids.getValue("admin")).map { it.name })
                assertEquals(
                    listOf(ids["l1"]),
                    personal.works(ids.getValue("bia")).map { it.libraryId },
                    "no automatic inclusion during the restore",
                )
                assertEquals(listOf("Depois"), personal.categories(ids.getValue("bia")).map { it.name })
                assertTrue(personal.autoAdd(ids.getValue("bia")))

                // Secrets were encrypted again with this installation's key.
                val webhook = app.get(WebhookService::class.java).list(ids.getValue("admin")).single()
                assertEquals("webhook-secret", webhook.headers.single().value)
                assertEquals("mal-secret", app.get(TrackerClientStore::class.java).client("myanimelist")?.clientSecret)
                assertTrue(admin.call("/backups").path("passwordSet").asBoolean(), "the schedule password came with the secrets")

                // Downloads: linked, adopted and reassigned outputs are downloaded chapters again; the unlinked one is gone.
                val queue = app.get(QueueStore::class.java)
                val downloaded = app.get(DownloadedChapterStore::class.java)
                val reader = app.get(ChapterOutputReader::class.java)
                listOf("d2", "d3").forEach { name ->
                    val chapter = checkNotNull(downloaded.downloaded(ids.getValue(name))) { name }
                    assertEquals(ids["l3"], chapter.libraryId)
                    assertNotNull(reader.images(chapter), name)
                }
                assertEquals(DownloadOrigin.IMPORTED, downloaded.downloaded(ids.getValue("d2"))?.origin)
                assertEquals(DownloadOrigin.RESTORED, downloaded.downloaded(ids.getValue("d3"))?.origin, "found without a record")
                val moved = downloaded.all().single { it.libraryId == ids["l1"] && it.sourceId == "second.source" }
                assertEquals(DownloadOrigin.RESTORED, moved.origin)
                assertNotNull(reader.images(moved))
                assertNull(downloaded.downloaded(ids.getValue("d4")), "the unlinked output has no downloaded chapter")
                // No job was created to bring downloads back.
                assertTrue(queue.jobs().isEmpty())
                assertTrue(outputs(app).keys.none { it == ids["d4"] || it == ids["d1"] })

                admin.call("/restore/undo", "POST")
            }

            // Undo: the state before the restore comes back; downloads already deleted stay deleted.
            TestServer.start(target, properties = runner.properties(mapOf("manga.secrets-key" to otherKey))).use { app ->
                val admin = Client(app, TestSessions.signIn("${app.base}/api", "/auth/login", "admin", TestSessions.PASSWORD), http)
                assertEquals(1, admin.call("/users").size())
                assertTrue(app.get(LibraryRepository::class.java).entryById(ids.getValue("l3")) == null)
                assertTrue(
                    admin
                        .call("/restore")
                        .path("report")
                        .path("undone")
                        .asBoolean(),
                )
                assertFalse(admin.call("/restore").path("undoAvailable").asBoolean())
                assertTrue(outputs(app).keys.none { it == ids["d4"] })
            }
        }
    }

    @Test
    fun `a backup without secrets restored on the same installation leaves configuration pending and the schedule off`() {
        Runner().use { runner ->
            val home = directory.resolve("a")
            TestServer.start(home, properties = runner.properties()).use { app ->
                val admin = client(app)
                admin.install(runner.privateIndex, listOf("test.package"), """[{"name":"Authorization","value":"Bearer repo-token"}]""")
                val l1 = admin.admit("test.package")
                val adminId = admin.call("/me").path("id").asString()
                app.get(PersonalLibraryService::class.java).apply {
                    add(adminId, setOf(l1))
                    setAutoAdd(adminId, true)
                }
                app.get(WebhookService::class.java).create(
                    adminId,
                    WebhookDraft(
                        "Avisos",
                        true,
                        WebhookMethod.POST,
                        "https://hooks.example/a",
                        listOf(WebhookHeader("X-Token", "v")),
                        null,
                        setOf(WebhookEvent.DOWNLOAD_FINISHED),
                    ),
                )
                app.get(TrackerClientService::class.java).save("myanimelist", "mal-client", "mal-secret", false)
                val downloaded = download(app, l1, "chapter-1", record = true)
                admin.call("/backups/password", "PUT", """{"password":"senha"}""")
                app.components.backups.service.saveSettings(
                    BackupSettings(groups = setOf(BackupGroup.USERS, BackupGroup.SETTINGS), usePassword = true, enabled = true),
                )
                // The catalog without the personal groups, and without the readable secrets.
                val groups =
                    (
                        BackupGroup.entries - BackupGroup.SECRETS - BackupGroup.PERSONAL_LIBRARIES -
                            BackupGroup.PERSONAL_DEFAULT_CATEGORIES
                    ).joinToString(
                        ",",
                    ) { "\"${it.id}\"" }
                val created = admin.call("/backups", "POST", """{"groups":[$groups],"password":"senha"}""")
                val backup =
                    Files.readAllBytes(
                        app.components.backups.directory
                            .resolve(created.path("id").asString()),
                    )

                admin.call("/restore", "POST", """{"keepDownloads":false}""")
                assertEquals(200, admin.upload(backup).statusCode())
                val opened = admin.call("/restore/open", "POST", """{"password":"senha"}""").path("session")
                assertEquals(
                    setOf("trackers", "repositories", "webhooks", "backup-password"),
                    opened.path("pending").map { it.asString() }.toSet(),
                )
                // The only source is already installed here, so the sources step goes on by itself.
                val reviewed = admin.call("/restore/sources/review", "POST").path("session")
                assertEquals(
                    "INSTALLED",
                    reviewed
                        .path("sources")
                        .single()
                        .path("state")
                        .asString(),
                    "already installed here",
                )
                assertEquals("WORKS", reviewed.path("step").asString())
                val confirm = admin.call("/restore/works/done", "POST").path("session")
                assertEquals("CONFIRM", confirm.path("step").asString())
                assertEquals(1, confirm.path("deletions").asInt(), "without keeping downloads every output goes")
                admin.call("/restore/apply", "POST")
                assertTrue(outputs(app).containsKey(downloaded))
                ids = mapOf("job" to downloaded, "admin" to adminId, "l1" to l1)
            }
            TestServer.start(home, properties = runner.properties()).use { app ->
                val admin = Client(app, TestSessions.signIn("${app.base}/api", "/auth/login", "admin", TestSessions.PASSWORD), http)
                val report = admin.call("/restore").path("report")
                assertEquals(
                    setOf("trackers", "repositories", "webhooks", "backup-password"),
                    report.path("pending").map { it.asString() }.toSet(),
                )
                val overview = admin.call("/backups")
                assertFalse(overview.path("passwordSet").asBoolean())
                assertFalse(overview.path("settings").path("enabled").asBoolean())
                assertEquals("PASSWORD_MISSING", overview.path("settings").path("disabledReason").asString())
                assertTrue(
                    app
                        .get(WebhookService::class.java)
                        .list(ids.getValue("admin"))
                        .single()
                        .headers
                        .isEmpty(),
                )
                assertNull(app.get(TrackerClientStore::class.java).client("myanimelist"))
                // The catalog came back; the personal group was not in the file, so the collection and preference stay.
                assertNotNull(app.get(LibraryRepository::class.java).entryById(ids.getValue("l1")))
                val personal = app.get(PersonalLibraryService::class.java)
                assertEquals(listOf(ids.getValue("l1")), personal.works(ids.getValue("admin")).map { it.libraryId })
                assertTrue(personal.autoAdd(ids.getValue("admin")))
                // No downloads: the downloaded chapter and its files are gone.
                assertNull(app.get(DownloadedChapterStore::class.java).downloaded(ids.getValue("job")))
                assertTrue(outputs(app).isEmpty())
            }
        }
    }

    private var ids: Map<String, String> = emptyMap()

    @Test
    fun `sources install only after confirmation and report why they could not`() {
        Runner().use { runner ->
            val backup: ByteArray
            TestServer.start(directory.resolve("a"), properties = runner.properties()).use { app ->
                val admin = client(app)
                admin.install(runner.publicIndex, listOf("test.package", "second.source"))
                admin.install(runner.privateIndex, listOf("third.source"), """[{"name":"Authorization","value":"Bearer repo-token"}]""")
                admin.admit("test.package")
                admin.admit("third.source")
                val groups = (BackupGroup.entries - BackupGroup.SECRETS).joinToString(",") { "\"${it.id}\"" }
                val created = admin.call("/backups", "POST", """{"groups":[$groups]}""")
                backup =
                    Files.readAllBytes(
                        app.components.backups.directory
                            .resolve(created.path("id").asString()),
                    )
            }
            TestServer.start(directory.resolve("b"), properties = runner.properties()).use { app ->
                val admin = client(app)
                admin.call("/restore", "POST", """{"keepDownloads":false}""")
                admin.upload(backup)
                admin.call("/restore/open", "POST", "{}")

                // The repository is down.
                runner.publish("""{"unavailable":true}""")
                val down = admin.call("/restore/sources/review", "POST").path("session").path("sources")
                assertTrue(
                    down.filter { it.path("repositoryUrl").asString() == runner.publicIndex }.all {
                        it.path("reason").asString() ==
                            "REPOSITORY_UNAVAILABLE"
                    },
                )
                val failed =
                    admin
                        .call(
                            "/restore/sources/install",
                            "POST",
                            """{"sourceIds":["test.package","second.source","third.source"]}""",
                        ).path("session")
                assertTrue(failed.path("sources").all { it.path("state").asString() == "FAILED" })
                assertTrue(app.get(SourceLifecycleService::class.java).installations().isEmpty())

                // Back up: the same version with another package, a newer version, and a private index without headers.
                runner.publish(
                    """{"sources":[{"id":"test.package","version":"1.0.0","name":"Repackaged"},{"id":"second.source","version":"1.1.0"},{"id":"third.source","version":"1.0.0"}]}""",
                )
                admin.call("/restore/sources/install", "POST", """{"sourceIds":["test.package","second.source","third.source"]}""")
                val sources = admin.awaitInstalls().path("sources").associate { it.path("sourceId").asString() to it }
                assertEquals("INTEGRITY", sources.getValue("test.package").path("reason").asString())
                assertEquals("INSTALLED", sources.getValue("second.source").path("state").asString())
                assertEquals("1.0.0", sources.getValue("second.source").path("backupVersion").asString())
                assertEquals("1.1.0", sources.getValue("second.source").path("offeredVersion").asString())
                assertEquals("HEADERS_MISSING", sources.getValue("third.source").path("reason").asString())

                // Works of sources that did not install start unchecked and cannot be checked.
                val works = admin.call("/restore/sources/done", "POST").path("session").path("works")
                assertTrue(works.none { it.path("selected").asBoolean() })
                val work = works.first().path("libraryId").asString()
                assertEquals(409, admin.response("/restore/works/$work", "PUT", """{"selected":true}""").statusCode())

                // Cancelling keeps only the installation that was confirmed.
                admin.call("/restore", "DELETE")
                assertEquals(listOf("second.source"), app.get(SourceLifecycleService::class.java).installations().map { it.sourceId })
            }
        }
    }
}
