package app.mangahappiness.server.http

import io.ktor.http.HttpStatusCode
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.IOException

class ApiErrorsTest {
    @Test
    fun `a site that blocks the server is a bad gateway with its own code and the end of the pause`() {
        assertEquals(HttpStatusCode.BadGateway, ApiErrors.sourceStatus("SERVER_BLOCKED"))
        val body = ApiJson.encodeToString(ApiError.serializer(), ApiError("SERVER_BLOCKED", pausedUntil = 1_800_000_000_000))
        assertEquals(
            """{"code":"SERVER_BLOCKED","operationId":null,"httpStatus":null,"message":null,"retryAfterSeconds":null,"pausedUntil":1800000000000}""",
            body,
        )
    }

    @Test
    fun `a site that makes its visitors wait answers as too many requests`() {
        assertEquals(HttpStatusCode.TooManyRequests, ApiErrors.sourceStatus("SOURCE_LIMITED"))
    }

    @Test
    fun `an unexpected failure is described by its causes and place, never by its messages`() {
        val cause = IOException("secret value")
        val described = ApiErrors.describe(IllegalStateException("private detail", cause))
        assertTrue(
            described.startsWith("java.lang.IllegalStateException < java.io.IOException at ApiErrorsTest.kt:"),
            described,
        )
        assertFalse(described.contains("secret") || described.contains("private"), described)
    }
}
