package app.mangahappiness.server.routes.management

import app.mangahappiness.application.stores.QueueStore
import app.mangahappiness.domain.models.source.session.Intervention
import app.mangahappiness.server.testing.TestJson
import app.mangahappiness.server.testing.TestServer
import app.mangahappiness.server.testing.TestSessions
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import org.junit.jupiter.api.io.TempDir
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.file.Path
import java.time.Duration

/** The reason a verification ended reaches the interface with its terminal state. */
@Timeout(120)
class InterventionEndApiTest {
    @TempDir lateinit var directory: Path
    private val http = HttpClient.newHttpClient()

    @Test
    fun `an ended verification carries why it ended, and an open one carries none`() {
        TestServer.start(directory).use { app ->
            val queue = app.get<QueueStore>()
            queue.saveIntervention(
                Intervention("ended", "session-a", "toon", "CANCELLED", "CHALLENGE", emptyList(), 3, 10, endReason = "SERVER_BLOCKED"),
            )
            queue.saveIntervention(Intervention("open", "session-b", "toon", "WAITING_FOR_HUMAN", "CHALLENGE", listOf("search"), 1, 20))
            // A later revision of the same verification keeps the reason it ended with.
            queue.saveIntervention(
                Intervention("ended", "session-a", "toon", "CANCELLED", "CHALLENGE", emptyList(), 4, 30, endReason = "SERVER_BLOCKED"),
            )
            val response =
                http.send(
                    HttpRequest
                        .newBuilder(URI(app.base + "/api/downloads"))
                        .timeout(Duration.ofSeconds(30))
                        .header("Cookie", TestSessions.cookie(app))
                        .GET()
                        .build(),
                    HttpResponse.BodyHandlers.ofString(),
                )
            assertEquals(200, response.statusCode(), response.body())
            val interventions = TestJson.readTree(response.body()).path("interventions").associateBy { it.path("id").asString() }
            assertEquals("SERVER_BLOCKED", interventions.getValue("ended").path("endReason").asString())
            assertEquals("CANCELLED", interventions.getValue("ended").path("state").asString())
            assertTrue(interventions.getValue("open").path("endReason").isNull, response.body())

            val cleared =
                http.send(
                    HttpRequest
                        .newBuilder(URI(app.base + "/api/interventions/history"))
                        .timeout(Duration.ofSeconds(30))
                        .header("Cookie", TestSessions.cookie(app))
                        .header("Origin", app.base)
                        .DELETE()
                        .build(),
                    HttpResponse.BodyHandlers.ofString(),
                )
            assertEquals(204, cleared.statusCode(), cleared.body())
            // A later runner refresh may publish the same terminal intervention again.
            queue.saveIntervention(
                Intervention("ended", "session-a", "toon", "CANCELLED", "CHALLENGE", emptyList(), 5, 40, endReason = "SERVER_BLOCKED"),
            )
            assertEquals(listOf("open"), queue.interventions(includeDismissed = false).map { it.id })
            assertEquals("SERVER_BLOCKED", queue.interventions().first { it.id == "ended" }.endReason)
        }
    }
}
