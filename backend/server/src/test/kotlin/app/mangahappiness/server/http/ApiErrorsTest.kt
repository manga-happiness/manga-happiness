package app.mangahappiness.server.http

import io.ktor.http.HttpStatusCode
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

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
}
