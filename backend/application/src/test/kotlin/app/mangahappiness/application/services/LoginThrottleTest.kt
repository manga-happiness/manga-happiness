package app.mangahappiness.application.services

import app.mangahappiness.application.AccountFailure
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class LoginThrottleTest {
    private val clock = ManualClock()
    private val throttle = LoginThrottle(clock)

    private fun account(name: String = "ana") = LoginThrottle.accountKey(name)

    private fun client(address: String = "a") = LoginThrottle.clientKey(address)

    private fun fail(vararg keys: LoginThrottle.Key) = throttle.begin(keys.toList()).failed()

    /** The wait the throttle asks for before an attempt on [keys], or null when it is evaluated. */
    private fun waitFor(vararg keys: LoginThrottle.Key): Long? =
        try {
            throttle.begin(keys.toList()).abandoned()
            null
        } catch (failure: AccountFailure) {
            assertEquals(AccountFailure.TOO_MANY_ATTEMPTS, failure.code)
            failure.retryAfterSeconds
        }

    @Test
    fun `the first failures are free and later ones grow exponentially up to five minutes`() {
        repeat(LoginThrottle.FREE_FAILURES - 1) { fail(account(), client()) }
        assertNull(waitFor(account(), client()))
        fail(account(), client())
        assertEquals(1, waitFor(account(), client()))
        clock.advance(1_000)
        fail(account(), client())
        assertEquals(2, waitFor(account(), client()))
        clock.advance(2_000)
        fail(account(), client())
        assertEquals(4, waitFor(account(), client()))
        repeat(20) {
            clock.advance(LoginThrottle.MAX_DELAY_MS)
            fail(account(), client("c-$it"))
        }
        assertEquals(300, waitFor(account(), client("new")))
        assertEquals(listOf(0L, 0L, 0L, 0L, 1_000L, 2_000L, 4_000L), (1..7).map { LoginThrottle.delay(it) })
        assertEquals(LoginThrottle.MAX_DELAY_MS, LoginThrottle.delay(100))
    }

    @Test
    fun `accounts and clients are throttled independently and success resets the keys it used`() {
        repeat(LoginThrottle.FREE_FAILURES) { fail(account(), client("client-$it")) }
        assertEquals(1, waitFor(account(), client("other")))
        assertNull(waitFor(account("bia"), client("other")))
        repeat(LoginThrottle.CLIENT_FREE_FAILURES) { fail(account("user-$it"), client("attacker")) }
        assertEquals(1, waitFor(account("someone"), client("attacker")))
        clock.advance(1_000)
        throttle.begin(listOf(account(), client("other"))).succeeded()
        fail(account(), client("other"))
        assertNull(waitFor(account(), client("other")))
    }

    @Test
    fun `a client address allows more failures than an account`() {
        repeat(LoginThrottle.FREE_FAILURES) { fail(account("user-$it"), client("home")) }
        assertNull(waitFor(account("ana"), client("home")))
        assertEquals(20, LoginThrottle.CLIENT_FREE_FAILURES)
    }

    @Test
    fun `changing addresses still meets the account count`() {
        repeat(LoginThrottle.FREE_FAILURES) { fail(account(), client("10.0.0.$it")) }
        assertEquals(1, waitFor(account(), client("10.9.9.9")))
    }

    @Test
    fun `a known device counts apart from its account`() {
        repeat(LoginThrottle.FREE_FAILURES + 3) {
            clock.advance(LoginThrottle.MAX_DELAY_MS)
            fail(account(), client("attacker-$it"))
        }
        assertEquals(8, waitFor(account(), client("owner")))
        assertNull(waitFor(LoginThrottle.deviceKey("phone", "ana-id"), client("owner")))
        repeat(LoginThrottle.FREE_FAILURES) { fail(LoginThrottle.deviceKey("phone", "ana-id"), client("owner")) }
        assertEquals(1, waitFor(LoginThrottle.deviceKey("phone", "ana-id"), client("owner")))
    }

    @Test
    fun `second-factor codes have counts of their own`() {
        repeat(LoginThrottle.FREE_FAILURES) { fail(LoginThrottle.secondFactorAccountKey("ana-id"), client()) }
        assertEquals(1, waitFor(LoginThrottle.secondFactorAccountKey("ana-id"), client()))
        assertNull(waitFor(account(), client()))
    }

    @Test
    fun `a burst never evaluates more than the free attempts`() {
        val pool = Executors.newFixedThreadPool(50)
        val start = CountDownLatch(1)
        val evaluated = AtomicInteger()
        val refused = AtomicInteger()
        val attempts = mutableListOf<LoginThrottle.Attempt>()
        val done = CountDownLatch(50)
        repeat(50) {
            pool.execute {
                start.await()
                try {
                    val attempt = throttle.begin(listOf(account(), client("c-$it")))
                    evaluated.incrementAndGet()
                    synchronized(attempts) { attempts += attempt }
                } catch (failure: AccountFailure) {
                    assertEquals(AccountFailure.TOO_MANY_ATTEMPTS, failure.code)
                    refused.incrementAndGet()
                } finally {
                    done.countDown()
                }
            }
        }
        start.countDown()
        done.await(30, TimeUnit.SECONDS)
        pool.shutdown()
        assertEquals(LoginThrottle.FREE_FAILURES, evaluated.get())
        assertEquals(50 - LoginThrottle.FREE_FAILURES, refused.get())
        attempts.forEach { it.failed() }
        assertEquals(1, waitFor(account(), client("later")))
    }

    @Test
    fun `old failures no longer count as consecutive`() {
        repeat(LoginThrottle.FREE_FAILURES - 1) { fail(account(), client()) }
        clock.advance(LoginThrottle.FORGET_AFTER_MS)
        fail(account(), client())
        assertNull(waitFor(account(), client()))
    }
}
