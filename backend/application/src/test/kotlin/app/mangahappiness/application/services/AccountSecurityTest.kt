package app.mangahappiness.application.services

import app.mangahappiness.application.AccountFailure
import app.mangahappiness.application.models.IssuedSession
import app.mangahappiness.application.models.SessionClient
import app.mangahappiness.application.models.SignInResult
import app.mangahappiness.domain.models.user.UserRole
import app.mangahappiness.domain.services.SecondFactorBusinessService
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

/** Known devices, session lifetimes and lists, and the second factor, through the account services. */
class AccountSecurityTest {
    private val fixture = AccountsFixture()

    private fun failure(block: () -> Unit) = assertThrows<AccountFailure> { block() }.code

    private fun signIn(
        username: String,
        password: String,
        address: String,
        device: String? = null,
        agent: String? = null,
    ): SignInResult = fixture.authentication.login(username, password, SessionClient(address, agent, device))

    private fun session(result: SignInResult): IssuedSession = (result as SignInResult.SignedIn).session

    /** The code the app shows now for the pending or active secret of [userId]. */
    private fun code(userId: String): String {
        val state = checkNotNull(fixture.secondFactorStore.secondFactor(userId))
        return SecondFactorBusinessService.code(state.secret, SecondFactorBusinessService.step(fixture.clock.now))
    }

    private fun withSecondFactor(userId: String): Pair<IssuedSession, List<String>> {
        val current = session(signIn("ana", "123456", "phone"))
        fixture.secondFactor.startSetup(userId, "123456")
        val codes = fixture.secondFactor.confirm(userId, IssuedSessionHash.of(current), code(userId))
        fixture.clock.advance(SecondFactorBusinessService.STEP_SECONDS * 1000)
        return current to codes
    }

    @Test
    fun `the owner signs in from a known device while others keep the account locked`() {
        val admin = fixture.setup.complete("ana", "123456")
        val device = checkNotNull(session(signIn("ana", "123456", "home")).deviceToken)
        repeat(LoginThrottle.FREE_FAILURES) {
            assertEquals(AccountFailure.INVALID_CREDENTIALS, failure { signIn("ana", "wrong", "attacker-$it") })
        }
        assertEquals(AccountFailure.TOO_MANY_ATTEMPTS, failure { signIn("ana", "123456", "new-browser") })
        val known = session(signIn("ana", "123456", "cgnat-address", device))
        assertEquals(device, known.deviceToken)
        assertEquals(admin.user.id, known.user.id)
    }

    @Test
    fun `two accounts share a known tablet`() {
        val admin = fixture.setup.complete("ana", "123456")
        fixture.management.create("bia", "654321", UserRole.READER.wire)
        val tablet = checkNotNull(session(signIn("ana", "123456", "tablet")).deviceToken)
        assertEquals(tablet, session(signIn("bia", "654321", "tablet", tablet)).deviceToken)
        repeat(LoginThrottle.FREE_FAILURES) { failure { signIn("bia", "wrong", "x-$it") } }
        assertNotNull(session(signIn("bia", "654321", "tablet", tablet)))
        check(admin.user.role == UserRole.ADMIN)
    }

    @Test
    fun `changing the password forgets the known devices`() {
        fixture.setup.complete("ana", "123456")
        val signed = session(signIn("ana", "123456", "home"))
        val device = checkNotNull(signed.deviceToken)
        fixture.account.changePassword(signed.user.id, IssuedSessionHash.of(signed), "123456", "abcdef")
        repeat(LoginThrottle.FREE_FAILURES) { failure { signIn("ana", "wrong", "attacker-$it") } }
        assertEquals(AccountFailure.TOO_MANY_ATTEMPTS, failure { signIn("ana", "abcdef", "home", device) })
    }

    @Test
    fun `a flood of unknown browsers is refused without checking passwords`() {
        fixture.setup.complete("ana", "123456")
        val release = CountDownLatch(1)
        val running = AtomicInteger()
        val gate = PasswordCheckGate(waiting = 2)
        val browsers =
            (1..3).map {
                thread {
                    gate.check(false) {
                        running.incrementAndGet()
                        release.await()
                    }
                }
            }
        // Every browser is inside the gate once its thread waits: one for its check to end, the others for their turn.
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        while (browsers.any { it.state != Thread.State.WAITING }) {
            check(System.nanoTime() < deadline) { "The browsers did not reach the gate" }
            Thread.sleep(5)
        }
        assertEquals(AccountFailure.TOO_MANY_ATTEMPTS, failure { gate.check(false) {} })
        // A known device is still checked at once.
        assertEquals("known", gate.check(true) { "known" })
        release.countDown()
        browsers.forEach { it.join(10_000) }
        assertEquals(3, running.get())
    }

    @Test
    fun `a session ends 90 days after sign-in however it is used`() {
        fixture.setup.complete("ana", "123456")
        val signed = session(signIn("ana", "123456", "home", agent = "Mozilla/5.0\u0007 (X11)"))
        repeat(89) {
            fixture.clock.advance(24L * 60 * 60 * 1000)
            assertNotNull(fixture.authentication.resolve(signed.token, "203.0.113.$it"))
        }
        fixture.clock.advance(24L * 60 * 60 * 1000)
        assertNull(fixture.authentication.resolve(signed.token))
        assertEquals("Mozilla/5.0 (X11)", AuthenticationService.userAgent("Mozilla/5.0\u0007 (X11)"))
    }

    @Test
    fun `users list and end only their own sessions`() {
        fixture.setup.complete("ana", "123456")
        fixture.management.create("bia", "654321", UserRole.READER.wire)
        val laptop = session(signIn("ana", "123456", "198.51.100.1", agent = "Firefox"))
        val phone = session(signIn("ana", "123456", "198.51.100.2", agent = "Chrome"))
        val other = session(signIn("bia", "654321", "198.51.100.3"))
        val list = fixture.sessionManagement.sessions(laptop.user.id)
        assertEquals(setOf("198.51.100.1", "198.51.100.2"), list.mapNotNull { it.clientAddress }.toSet() - "")
        val phonePublic = list.single { it.clientAddress == "198.51.100.2" }.publicId
        val bias =
            fixture.sessionManagement
                .sessions(other.user.id)
                .single()
                .publicId
        assertEquals(AccountFailure.SESSION_NOT_FOUND, failure { fixture.sessionManagement.end(laptop.user.id, bias) })
        assertNotNull(fixture.authentication.resolve(other.token))
        fixture.sessionManagement.end(laptop.user.id, phonePublic)
        assertNull(fixture.authentication.resolve(phone.token))
        val third = session(signIn("ana", "123456", "198.51.100.4"))
        fixture.sessionManagement.endOthers(laptop.user.id, IssuedSessionHash.of(laptop))
        assertNotNull(fixture.authentication.resolve(laptop.token))
        assertNull(fixture.authentication.resolve(third.token))
    }

    @Test
    fun `activating the second factor needs the password and a code and ends other sessions`() {
        val admin = fixture.setup.complete("ana", "123456")
        val id = admin.user.id
        assertEquals(AccountFailure.CURRENT_PASSWORD_INVALID, failure { fixture.secondFactor.startSetup(id, "wrong") })
        val enrollment = fixture.secondFactor.startSetup(id, "123456")
        assertTrue(enrollment.uri.startsWith("otpauth://totp/Manga%20Happiness%3Aana%40manga.example.org?secret=${enrollment.secret}"))
        assertFalse(fixture.secondFactor.active(id))
        assertEquals(
            AccountFailure.INVALID_SECOND_FACTOR,
            failure { fixture.secondFactor.confirm(id, IssuedSessionHash.of(admin), "000000") },
        )
        val laptop = session(signIn("ana", "123456", "laptop"))
        val codes = fixture.secondFactor.confirm(id, IssuedSessionHash.of(admin), code(id))
        assertEquals(10, codes.size)
        assertTrue(codes.all { Regex("[a-z2-7]{5}-[a-z2-7]{5}").matches(it) })
        assertTrue(fixture.secondFactor.active(id))
        assertNotNull(fixture.authentication.resolve(admin.token))
        assertNull(fixture.authentication.resolve(laptop.token))
    }

    @Test
    fun `an abandoned setup expires after fifteen minutes`() {
        val admin = fixture.setup.complete("ana", "123456")
        fixture.secondFactor.startSetup(admin.user.id, "123456")
        fixture.clock.advance(SecondFactorService.SETUP_LIFETIME_MS + 1)
        val late = code(admin.user.id)
        assertEquals(
            AccountFailure.SECOND_FACTOR_SETUP_EXPIRED,
            failure {
                fixture.secondFactor.confirm(admin.user.id, IssuedSessionHash.of(admin), late)
            },
        )
        assertTrue(signIn("ana", "123456", "home") is SignInResult.SignedIn)
    }

    @Test
    fun `sign-in asks for the code after the right password only`() {
        val admin = fixture.setup.complete("ana", "123456")
        withSecondFactor(admin.user.id)
        assertEquals(AccountFailure.INVALID_CREDENTIALS, failure { signIn("ana", "wrong", "home") })
        val step = signIn("ana", "123456", "home") as SignInResult.SecondFactorRequired
        val client = SessionClient("home")
        assertEquals(
            AccountFailure.INVALID_SECOND_FACTOR,
            failure { fixture.authentication.completeSecondFactor(step.challengeToken, "000000", null, client) },
        )
        val signed = fixture.authentication.completeSecondFactor(step.challengeToken, code(admin.user.id), null, client)
        assertNull(signed.recoveryCodesLeft)
        assertNotNull(fixture.authentication.resolve(signed.token))
        // The step is used once.
        assertEquals(
            AccountFailure.INVALID_CREDENTIALS,
            failure { fixture.authentication.completeSecondFactor(step.challengeToken, code(admin.user.id), null, client) },
        )
    }

    @Test
    fun `a code works once and the step ends after five wrong ones or five minutes`() {
        val admin = fixture.setup.complete("ana", "123456")
        withSecondFactor(admin.user.id)
        val client = SessionClient("home")
        val first = signIn("ana", "123456", "home") as SignInResult.SecondFactorRequired
        val current = code(admin.user.id)
        fixture.authentication.completeSecondFactor(first.challengeToken, current, null, client)
        val second = signIn("ana", "123456", "home") as SignInResult.SecondFactorRequired
        assertEquals(
            AccountFailure.INVALID_SECOND_FACTOR,
            failure {
                fixture.authentication.completeSecondFactor(second.challengeToken, current, null, client)
            },
        )
        repeat(3) { failure { fixture.authentication.completeSecondFactor(second.challengeToken, "111111", null, client) } }
        assertEquals(
            AccountFailure.INVALID_CREDENTIALS,
            failure {
                fixture.authentication.completeSecondFactor(second.challengeToken, "111111", null, client)
            },
        )
        fixture.clock.advance(LoginThrottle.MAX_DELAY_MS)
        val third = signIn("ana", "123456", "elsewhere") as SignInResult.SecondFactorRequired
        fixture.clock.advance(AuthenticationService.CHALLENGE_LIFETIME_MS + 1)
        assertEquals(
            AccountFailure.INVALID_CREDENTIALS,
            failure {
                fixture.authentication.completeSecondFactor(
                    third.challengeToken,
                    code(admin.user.id),
                    null,
                    SessionClient("elsewhere"),
                )
            },
        )
    }

    @Test
    fun `a recovery code replaces the app once`() {
        val admin = fixture.setup.complete("ana", "123456")
        val (_, codes) = withSecondFactor(admin.user.id)
        val step = signIn("ana", "123456", "away") as SignInResult.SecondFactorRequired
        val signed = fixture.authentication.completeSecondFactor(step.challengeToken, null, codes[0].uppercase(), SessionClient("away"))
        assertEquals(9, signed.recoveryCodesLeft)
        val again = signIn("ana", "123456", "away") as SignInResult.SecondFactorRequired
        assertEquals(
            AccountFailure.INVALID_SECOND_FACTOR,
            failure { fixture.authentication.completeSecondFactor(again.challengeToken, null, codes[0], SessionClient("away")) },
        )
    }

    @Test
    fun `new recovery codes replace the old ones`() {
        val admin = fixture.setup.complete("ana", "123456")
        val (_, old) = withSecondFactor(admin.user.id)
        val fresh = fixture.secondFactor.regenerateRecoveryCodes(admin.user.id, "123456", code(admin.user.id))
        assertEquals(10, fresh.size)
        assertFalse(fixture.secondFactor.verify(admin.user.id, null, old[1]))
        assertTrue(fixture.secondFactor.verify(admin.user.id, null, fresh[1]))
    }

    @Test
    fun `the owner turns the second factor off only with proof`() {
        val admin = fixture.setup.complete("ana", "123456")
        val (_, codes) = withSecondFactor(admin.user.id)
        assertEquals(
            AccountFailure.INVALID_SECOND_FACTOR,
            failure { fixture.secondFactor.disable(admin.user.id, "123456", "000000", null) },
        )
        assertEquals(
            AccountFailure.CURRENT_PASSWORD_INVALID,
            failure { fixture.secondFactor.disable(admin.user.id, "wrong", null, codes[2]) },
        )
        fixture.secondFactor.disable(admin.user.id, "123456", null, codes[2])
        assertFalse(fixture.secondFactor.active(admin.user.id))
        assertTrue(signIn("ana", "123456", "home") is SignInResult.SignedIn)
    }

    @Test
    fun `an administrator turns off another account's second factor and its access`() {
        val admin = fixture.setup.complete("ana", "123456")
        val (current, _) = withSecondFactor(admin.user.id)
        val device = checkNotNull(current.deviceToken)
        fixture.secondFactor.disableForUser(admin.user.id)
        assertFalse(fixture.secondFactor.active(admin.user.id))
        assertNull(fixture.authentication.resolve(current.token))
        repeat(LoginThrottle.FREE_FAILURES) { failure { signIn("ana", "wrong", "attacker-$it") } }
        assertEquals(AccountFailure.TOO_MANY_ATTEMPTS, failure { signIn("ana", "123456", "home", device) })
        assertEquals(AccountFailure.SECOND_FACTOR_NOT_ACTIVE, failure { fixture.secondFactor.disableForUser(admin.user.id) })
    }
}

/** The token hash of an issued session, as the request authentication hands it to the services. */
private object IssuedSessionHash {
    fun of(session: IssuedSession) = AuthenticationService.hash(session.token)
}
