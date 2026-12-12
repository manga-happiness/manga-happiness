package app.mangahappiness.server.routes.sources

import app.mangahappiness.infrastructure.runtime.process.RunnerSupervisor
import app.mangahappiness.infrastructure.runtime.process.RunnerSupervisorState
import app.mangahappiness.server.http.session
import app.mangahappiness.server.testing.TestJson
import app.mangahappiness.server.testing.TestServer
import app.mangahappiness.server.testing.TestSessions
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import org.junit.jupiter.api.io.TempDir
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.file.Path
import java.time.Duration

@Timeout(60)
class RunnerContractApiTest {
    @TempDir lateinit var directory: Path
    private val json = TestJson

    @Test
    fun `a runner contract violation reaches the application API only as its error code`() {
        run {
            TestServer
                .start(directory)
                .use { app ->
                    val port = app.port
                    // The cookie URL violates the contract, so the configuration never leaves the backend.
                    val request =
                        """{"expectedGeneration":1,"identity":{"userAgent":"Agent/1","policy":"fixed",""" +
                            """"cookies":[{"url":"file:///private-cookie-origin","cookie":"secret-cookie-value"}]}}"""
                    val response =
                        HttpClient.newHttpClient().use { http ->
                            http.send(
                                HttpRequest
                                    .newBuilder(URI("http://127.0.0.1:$port/api/sessions/session-1/identity"))
                                    .timeout(Duration.ofSeconds(10))
                                    .header("Cookie", TestSessions.cookie(app))
                                    .header("Content-Type", "application/json")
                                    .PUT(HttpRequest.BodyPublishers.ofString(request))
                                    .build(),
                                HttpResponse.BodyHandlers.ofString(),
                            )
                        }
                    val body = json.readTree(response.body())
                    assertEquals(502, response.statusCode())
                    assertEquals("RUNNER_CONTRACT_VIOLATION", body.path("code").asString())
                    assertEquals(
                        setOf("code"),
                        body
                            .properties()
                            .filterNot { it.value.isNull }
                            .map { it.key }
                            .toSet(),
                    )
                    assertFalse(response.body().contains("secret-cookie-value"))
                    assertFalse(response.body().contains("private-cookie-origin"))
                    // Validated before anything starts: no runner process ever saw it.
                    assertEquals(RunnerSupervisorState.STOPPED, app.get<RunnerSupervisor>().state)
                }
        }
    }
}
