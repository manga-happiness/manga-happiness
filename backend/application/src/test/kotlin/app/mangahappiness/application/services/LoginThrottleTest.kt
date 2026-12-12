package app.mangahappiness.application.services

import app.mangahappiness.application.AccountFailure
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertDoesNotThrow
import org.junit.jupiter.api.assertThrows

class LoginThrottleTest {
    private val clock = ManualClock()
    private val throttle = LoginThrottle(clock)

    private fun waitFor(
        username: String,
        client: String,
    ): Long? =
        try {
            throttle.check(username, client)
            null
        } catch (failure: AccountFailure) {
            assertEquals(AccountFailure.TOO_MANY_ATTEMPTS, failure.code)
            failure.retryAfterSeconds
        }

    @Test
    fun `the first failures are free and later ones grow exponentially up to five minutes`() {
        repeat(LoginThrottle.FREE_FAILURES - 1) { throttle.failed("ana", "a") }
        assertDoesNotThrow { throttle.check("ana", "a") }
        throttle.failed("ana", "a")
        assertEquals(1, waitFor("ana", "a"))
        clock.advance(1_000)
        throttle.failed("ana", "a")
        assertEquals(2, waitFor("ana", "a"))
        clock.advance(2_000)
        throttle.failed("ana", "a")
        assertEquals(4, waitFor("ana", "a"))
        repeat(20) { throttle.failed("ana", "a") }
        assertEquals(300, waitFor("ana", "a"))
        assertEquals(listOf(0L, 0L, 0L, 0L, 1_000L, 2_000L, 4_000L), (1..7).map(LoginThrottle::delay))
        assertEquals(LoginThrottle.MAX_DELAY_MS, LoginThrottle.delay(100))
    }

    @Test
    fun `usernames and clients are throttled independently and success resets both`() {
        repeat(LoginThrottle.FREE_FAILURES) { throttle.failed("ana", "client-$it") }
        assertEquals(1, waitFor("ana", "other"))
        assertEquals(null, waitFor("bia", "other"))
        repeat(LoginThrottle.FREE_FAILURES) { throttle.failed("user-$it", "attacker") }
        assertEquals(1, waitFor("someone", "attacker"))
        clock.advance(1_000)
        throttle.succeeded("ana", "other")
        throttle.failed("ana", "other")
        assertEquals(null, waitFor("ana", "other"))
    }

    @Test
    fun `old failures no longer count as consecutive`() {
        repeat(LoginThrottle.FREE_FAILURES - 1) { throttle.failed("ana", "a") }
        clock.advance(LoginThrottle.FORGET_AFTER_MS)
        throttle.failed("ana", "a")
        assertEquals(null, waitFor("ana", "a"))
    }
}
