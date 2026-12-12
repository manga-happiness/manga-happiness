package app.mangahappiness.infrastructure.storage

import app.mangahappiness.application.AutomationFailure
import app.mangahappiness.application.models.UserUpdate
import app.mangahappiness.application.models.WebhookDraft
import app.mangahappiness.application.services.WebhookContexts
import app.mangahappiness.application.services.WebhookCoordinator
import app.mangahappiness.application.services.WebhookService
import app.mangahappiness.application.stores.CategoryStore
import app.mangahappiness.application.stores.LibraryAutomationStore
import app.mangahappiness.application.stores.UserStore
import app.mangahappiness.application.stores.WebhookStore
import app.mangahappiness.domain.models.catalog.CatalogSnapshot
import app.mangahappiness.domain.models.catalog.Chapter
import app.mangahappiness.domain.models.catalog.Manga
import app.mangahappiness.domain.models.catalog.MangaDetails
import app.mangahappiness.domain.models.download.DownloadJob
import app.mangahappiness.domain.models.download.DownloadSettings
import app.mangahappiness.domain.models.download.JobOrigin
import app.mangahappiness.domain.models.download.JobStatus
import app.mangahappiness.domain.models.library.CategoryRule
import app.mangahappiness.domain.models.source.SourceReference
import app.mangahappiness.domain.models.source.session.Intervention
import app.mangahappiness.domain.models.user.User
import app.mangahappiness.domain.models.user.UserRole
import app.mangahappiness.domain.models.user.Username
import app.mangahappiness.domain.models.webhook.DeliveryState
import app.mangahappiness.domain.models.webhook.WebhookDelivery
import app.mangahappiness.domain.models.webhook.WebhookEvent
import app.mangahappiness.domain.models.webhook.WebhookHeader
import app.mangahappiness.domain.models.webhook.WebhookMethod
import app.mangahappiness.domain.models.webhook.WebhookRuleViolation
import app.mangahappiness.infrastructure.storage.exposed.tables.DomainEventsTable
import app.mangahappiness.infrastructure.storage.exposed.tables.WebhookHeadersTable
import app.mangahappiness.infrastructure.webhooks.HttpWebhookSender
import app.mangahappiness.infrastructure.webhooks.MustacheWebhookRenderer
import com.sun.net.httpserver.HttpServer
import org.jetbrains.exposed.v1.jdbc.insert
import org.jetbrains.exposed.v1.jdbc.selectAll
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir
import java.net.InetSocketAddress
import java.nio.file.Path
import java.time.Duration
import java.util.UUID
import java.util.concurrent.AbstractExecutorService
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit

@WithPersistence
class WebhookDeliveryTest {
    @TempDir lateinit var directory: Path
    private var time = 10_000L

    /** Requests the local endpoint received: path, headers and body. */
    private val received = CopyOnWriteArrayList<Triple<String, Map<String, String>, String>>()

    @Volatile private var status = 200

    @Volatile private var delayMillis = 0L
    private val server =
        HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            createContext("/") { exchange ->
                received +=
                    Triple(
                        exchange.requestURI.toString(),
                        exchange.requestHeaders.mapValues {
                            it.value.joinToString(",")
                        },
                        exchange.requestBody.readAllBytes().decodeToString(),
                    )
                if (delayMillis > 0) Thread.sleep(delayMillis)
                if (status in 300..399) exchange.responseHeaders.add("Location", "http://127.0.0.1:1/elsewhere")
                exchange.sendResponseHeaders(status, -1)
                exchange.close()
            }
            start()
        }
    private val base = "http://127.0.0.1:${server.address.port}"

    @AfterEach
    fun stop() = server.stop(0)

    /** Runs submitted work in the calling thread, so a tick finishes its deliveries before returning. */
    private object Direct : AbstractExecutorService() {
        override fun execute(command: Runnable) = command.run()

        override fun shutdown() = Unit

        override fun shutdownNow(): MutableList<Runnable> = mutableListOf()

        override fun isShutdown() = false

        override fun isTerminated() = false

        override fun awaitTermination(
            timeout: Long,
            unit: TimeUnit,
        ) = true
    }

    private inner class Context(
        sender: HttpWebhookSender = HttpWebhookSender(Duration.ofSeconds(2), Duration.ofSeconds(2)),
        publicBase: String = "https://manga.example",
    ) {
        val database =
            PersistenceFixture(
                directory.resolve("webhooks-${UUID.randomUUID()}.sqlite"),
            ).also { it.installFixtureSource("toon") }
        val repositories = BusinessRepositories(database)
        val library = libraryRepository(database)
        val store = database.bean<WebhookStore>()
        val categories = database.bean<CategoryStore>()
        val users = database.bean<UserStore>()
        val contexts = WebhookContexts(library, repositories, database.bean<LibraryAutomationStore>(), categories, publicBase)
        val renderer = MustacheWebhookRenderer()
        val service = WebhookService(store, renderer, sender, contexts, categories, users, { time })
        val coordinator = WebhookCoordinator(store, renderer, sender, contexts, categories, users, { time }, executor = Direct)
        val ana = user("ana")
        val bia = user("bia")

        fun user(name: String): String {
            val user = User(UUID.randomUUID().toString(), Username.parse(name), UserRole.READER, false, 1, 1, 1)
            users.create(user, "hash")
            return user.id
        }

        fun draft(
            events: Set<WebhookEvent> = setOf(WebhookEvent.INTERVENTION_REQUIRED),
            url: String = "$base/notify?source={{intervention.sourceId}}",
            body: String? = """{"link":"{{intervention.link}}","who":"{{owner.username}}","work":"{{work.title}}"}""",
            rule: CategoryRule = CategoryRule.ALL,
        ) = WebhookDraft(
            "Avisos",
            true,
            WebhookMethod.POST,
            url,
            listOf(WebhookHeader("Content-Type", "application/json"), WebhookHeader("Authorization", "Bearer very-secret")),
            body,
            events,
            rule,
        )

        fun intervention(id: String = "iv-1") =
            repositories.saveIntervention(
                Intervention(
                    id,
                    "session-1",
                    "toon",
                    "WAITING_FOR_HUMAN",
                    "READER_VERIFICATION_REQUIRED",
                    listOf("op"),
                    1,
                    time,
                    sourceRevision = "fixture-a",
                ),
            )
    }

    @Test
    fun `header values are encrypted, private to their owner and deleted with the user`() {
        val context = Context()
        val webhook = context.service.create(context.ana, context.draft())
        val rows =
            context.database.persistence.db
                .read { WebhookHeadersTable.selectAll().map { it[WebhookHeadersTable.valueSecret] } }
        assertEquals(2, rows.size)
        assertTrue(rows.all { it.startsWith("v1:") && !it.contains("very-secret") })
        assertEquals(
            "Bearer very-secret",
            context.service
                .get(context.ana, webhook.id)
                .headers
                .last()
                .value,
        )
        assertEquals(
            AutomationFailure.WEBHOOK_NOT_FOUND,
            assertThrows<AutomationFailure> { context.service.get(context.bia, webhook.id) }.code,
        )
        assertTrue(context.service.list(context.bia).isEmpty())
        assertTrue(
            context.service
                .overview()
                .single()
                .webhook.headers
                .all { it.value.isEmpty() },
        )

        context.users.remove(context.ana) { _, _ -> }
        assertNull(context.store.webhook(webhook.id))
    }

    @Test
    fun `saving renders every subscribed event and refuses invalid templates and URLs`() {
        val context = Context()
        assertEquals(
            WebhookRuleViolation.INVALID_TEMPLATE,
            assertThrows<WebhookRuleViolation> { context.service.create(context.ana, context.draft(body = "{{#chapters}} open")) }.code,
        )
        assertEquals(
            WebhookRuleViolation.INVALID_URL,
            assertThrows<WebhookRuleViolation> { context.service.create(context.ana, context.draft(url = "file:///etc/passwd")) }.code,
        )
        assertTrue(context.store.all().isEmpty())
        val preview = context.service.preview(context.ana, context.draft(), WebhookEvent.INTERVENTION_REQUIRED)
        assertEquals("$base/notify?source=sample.source", preview.url)
        assertTrue(received.isEmpty())
    }

    @Test
    fun `links start with the public base and its deployment prefix`() {
        val context = Context(publicBase = "https://host/exemplo")
        context.service.create(context.ana, context.draft())
        context.intervention()
        context.repositories.saveIntervention(
            Intervention(
                "iv-1",
                "session-1",
                "toon",
                "WAITING_FOR_HUMAN",
                "READER_VERIFICATION_REQUIRED",
                listOf("op"),
                1,
                time + 1,
                sourceRevision = "fixture-a",
            ),
        )
        context.coordinator.tick()

        val body = received.single().third
        assertTrue(body.contains("\"link\":\"https://host/exemplo/interventions/iv-1"), body)
    }

    @Test
    fun `an intervention is delivered once whatever the number of updates`() {
        val context = Context()
        val webhook = context.service.create(context.ana, context.draft())
        context.service.create(context.bia, context.draft(events = setOf(WebhookEvent.DOWNLOAD_FINISHED)))
        context.intervention()
        context.repositories.saveIntervention(
            Intervention(
                "iv-1",
                "session-1",
                "toon",
                "WAITING_FOR_HUMAN",
                "READER_VERIFICATION_REQUIRED",
                listOf("op", "op-2"),
                2,
                time + 1,
                sourceRevision = "fixture-a",
            ),
        )
        context.coordinator.tick()
        context.coordinator.tick()

        assertEquals(1, received.size)
        val (path, headers, body) = received.single()
        assertEquals("/notify?source=toon", path)
        assertEquals("Bearer very-secret", headers["Authorization"])
        assertTrue(body.contains("https://manga.example/interventions/iv-1"), body)
        assertTrue(body.contains("\"who\":\"ana\""), body)
        val delivery = context.store.deliveries(webhook.id, 10).single()
        assertEquals(DeliveryState.SENT, delivery.state)
        assertEquals(200, delivery.httpStatus)
        assertFalse(delivery.context.toString().contains("very-secret"))
    }

    @Test
    fun `discoveries are delivered once per work with their chapters and follow category rules`() {
        val context = Context()
        val manga = Manga(SourceReference("toon", "42", """{"id":"42"}"""), "Obra")

        fun chapter(number: Int) =
            Chapter(SourceReference("toon", "c$number", """{"id":"c$number"}"""), "42", "Capítulo $number", "$number")
        val entry = context.library.add(CatalogSnapshot(MangaDetails(manga, listOf(chapter(1)), "fixture-a"), time))
        val weekly = context.categories.create("Semanal")
        val body = """{{#chapters}}{{name}};{{/chapters}}{{count}}"""
        context.service.create(context.ana, context.draft(events = setOf(WebhookEvent.CHAPTERS_DISCOVERED), url = "$base/all", body = body))
        context.service.create(
            context.bia,
            context.draft(
                events = setOf(WebhookEvent.CHAPTERS_DISCOVERED),
                url = "$base/weekly",
                body = body,
                rule = CategoryRule(include = setOf(weekly.id)),
            ),
        )

        context.library.refreshSnapshot(
            entry.identity,
            entry.membershipRevision,
            CatalogSnapshot(MangaDetails(manga, listOf(chapter(3), chapter(2), chapter(1)), "fixture-a"), time),
        )
        context.coordinator.tick()
        assertEquals(listOf("/all"), received.map { it.first })
        assertEquals("Capítulo 3;Capítulo 2;2", received.single().third)

        context.categories.assign(entry.libraryId, setOf(weekly.id))
        val current = checkNotNull(context.library.entryById(entry.libraryId))
        context.library.refreshSnapshot(
            current.identity,
            current.membershipRevision,
            CatalogSnapshot(MangaDetails(manga, listOf(chapter(4), chapter(3), chapter(2), chapter(1)), "fixture-a"), time),
        )
        context.coordinator.tick()
        assertEquals(listOf("/all", "/all", "/weekly"), received.map { it.first }.sorted())
    }

    @Test
    fun `a disabled owner gets no deliveries`() {
        val context = Context()
        context.service.create(context.ana, context.draft())
        context.users.update(context.ana) { target, _ -> UserUpdate(target.copy(disabled = true)) }
        context.intervention()
        context.coordinator.tick()
        assertTrue(received.isEmpty())
    }

    @Test
    fun `failures are retried three times with growing waits, redirects are not followed and history can be resent`() {
        val context = Context()
        val webhook = context.service.create(context.ana, context.draft())
        status = 500
        context.intervention()
        context.coordinator.tick()
        var delivery = context.store.deliveries(webhook.id, 1).single()
        assertEquals(DeliveryState.PENDING, delivery.state)
        assertEquals(1, delivery.attempts)
        assertEquals("WEBHOOK_HTTP_STATUS", delivery.errorCode)
        context.coordinator.tick()
        assertEquals(1, received.size)
        time += 2_000
        context.coordinator.tick()
        time += 4_000
        context.coordinator.tick()
        delivery = context.store.deliveries(webhook.id, 1).single()
        assertEquals(DeliveryState.FAILED, delivery.state)
        assertEquals(3, delivery.attempts)
        assertEquals(3, received.size)

        status = 302
        val resent = context.service.resend(context.ana, webhook.id, delivery.id)
        context.coordinator.tick()
        val redirected = checkNotNull(context.store.delivery(resent.id))
        assertEquals(302, redirected.httpStatus)
        assertEquals(4, received.size)

        status = 204
        val test = context.service.test(context.ana, webhook.id, WebhookEvent.CHAPTERS_DISCOVERED)
        assertEquals(DeliveryState.SENT, test.state)
        assertTrue(context.store.deliveries(webhook.id, 100).any { it.test })
    }

    @Test
    fun `a slow endpoint times out and deliveries left in flight are resumed`() {
        val context = Context(HttpWebhookSender(Duration.ofSeconds(1), Duration.ofMillis(300)))
        val webhook = context.service.create(context.ana, context.draft())
        delayMillis = 1_000
        val test = context.service.test(context.ana, webhook.id, WebhookEvent.INTERVENTION_REQUIRED)
        assertEquals("WEBHOOK_TIMEOUT", test.errorCode)
        delayMillis = 0

        context.store.enqueue(
            WebhookDelivery(
                "dl-stuck",
                webhook.id,
                null,
                "intervention.required",
                mapOf("event" to "intervention.required"),
                false,
                DeliveryState.IN_FLIGHT,
                1,
                time + 60_000,
                null,
                null,
                time,
                time,
            ),
        )
        WebhookCoordinator(context.store, context.renderer, HttpWebhookSender(), context.contexts, context.categories, context.users, {
            time
        }, executor = Direct).tick()
        assertEquals(DeliveryState.SENT, context.store.delivery("dl-stuck")?.state)
    }

    @Test
    fun `downloads are delivered when they start and finish, and automatic ones also as new chapters`() {
        val context = Context()
        val events = setOf(WebhookEvent.DOWNLOAD_STARTED, WebhookEvent.DOWNLOAD_FINISHED, WebhookEvent.NEW_CHAPTER_DOWNLOADED)
        context.service.create(
            context.ana,
            context.draft(events = events, url = "$base/{{event}}", body = "{{download.status}} {{download.chapterNumber}} {{trigger}}"),
        )
        val job =
            context.repositories.submit(
                DownloadJob(
                    "job-1",
                    "toon",
                    "42",
                    "c7",
                    "Obra",
                    "Capítulo 7",
                    SourceReference("toon", "c7", """{"id":"c7"}"""),
                    DownloadSettings().outputOptions(),
                    createdAt = time,
                    updatedAt = time,
                    sourceRevision = "fixture-a",
                    chapterNumber = "7",
                    origin = JobOrigin.AUTOMATIC,
                ),
            )
        context.repositories.updateJob(job.copy(status = JobStatus.FETCHING_PAGES))
        val started = checkNotNull(context.repositories.job("job-1"))
        context.repositories.updateJob(started.copy(status = JobStatus.DOWNLOADING))
        val downloading = checkNotNull(context.repositories.job("job-1"))
        context.repositories.updateJob(downloading.copy(status = JobStatus.COMPLETED))
        // Deliveries of one webhook leave one at a time, in the order of their events.
        repeat(3) { context.coordinator.tick() }
        assertEquals(listOf("/download.started", "/download.finished", "/new_chapter.downloaded"), received.map { it.first })

        assertEquals(
            mapOf(
                "/download.started" to "FETCHING_PAGES 7 automatic",
                "/download.finished" to "COMPLETED 7 automatic",
                "/new_chapter.downloaded" to "COMPLETED 7 automatic",
            ),
            received.associate { it.first to it.third },
        )
    }

    @Test
    fun `a download event keeps its data after its job leaves the history, also when resent`() {
        val context = Context()
        val webhook =
            context.service.create(
                context.ana,
                context.draft(
                    events = setOf(WebhookEvent.DOWNLOAD_FINISHED),
                    url = "$base/{{event}}",
                    body = "{{download.status}} {{download.chapterName}} {{download.chapterNumber}} {{work.title}} {{trigger}}",
                ),
            )
        val job =
            context.repositories.submit(
                DownloadJob(
                    "job-gone",
                    "toon",
                    "42",
                    "c8",
                    "Obra",
                    "Capítulo 8",
                    SourceReference("toon", "c8", """{"id":"c8"}"""),
                    DownloadSettings().outputOptions(),
                    createdAt = time,
                    updatedAt = time,
                    sourceRevision = "fixture-a",
                    chapterNumber = "8",
                ),
            )
        context.repositories.updateJob(job.copy(status = JobStatus.FAILED, errorCode = "SOURCE_FAILED"))
        // The job leaves the history before the event is dispatched.
        context.repositories.deleteJob("job-gone")
        context.coordinator.tick()
        assertEquals(listOf("/download.finished" to "FAILED Capítulo 8 8 Obra manual"), received.map { it.first to it.third })

        // A resend uses the content of the event, the job being long gone.
        val delivery = context.store.deliveries(webhook.id, 1).single()
        context.service.resend(context.ana, webhook.id, delivery.id)
        context.coordinator.tick()
        assertEquals(listOf("FAILED Capítulo 8 8 Obra manual", "FAILED Capítulo 8 8 Obra manual"), received.map { it.third })
    }
}
