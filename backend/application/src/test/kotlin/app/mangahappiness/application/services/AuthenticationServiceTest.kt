package app.mangahappiness.application.services

import app.mangahappiness.application.AccountFailure
import app.mangahappiness.domain.models.user.UserRole
import app.mangahappiness.domain.models.user.UserRuleViolation
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

class AuthenticationServiceTest {
    private val fixture = AccountsFixture()

    @Test
    fun `setup creates one administrator, signs it in and can never run again`() {
        assertTrue(fixture.setup.required())
        assertEquals(INVALID_USERNAME, assertThrows<UserRuleViolation> { fixture.setup.complete(" ", "123456") }.code)
        assertEquals(INVALID_PASSWORD, assertThrows<UserRuleViolation> { fixture.setup.complete("ana", "12345") }.code)
        assertFalse(fixture.accounts.hasUsers())

        val session = fixture.setup.complete(" Ana ", "123456")
        assertEquals("Ana", session.user.username.value)
        assertEquals(UserRole.ADMIN, session.user.role)
        assertEquals(
            session.user.id,
            fixture.authentication
                .resolve(session.token)
                ?.user
                ?.id,
        )
        assertFalse(fixture.setup.required())
        assertEquals(
            AccountFailure.SETUP_ALREADY_COMPLETED,
            assertThrows<AccountFailure> { fixture.setup.complete("bia", "123456") }.code,
        )
        assertEquals(1, fixture.accounts.users().size)
    }

    @Test
    fun `a setup that loses the race reports it is completed`() {
        val other = SetupService(fixture.accounts, fixture.hasher, fixture.authentication, fixture.clock)
        assertTrue(other.required())
        fixture.setup.complete("ana", "123456")
        assertEquals(AccountFailure.SETUP_ALREADY_COMPLETED, assertThrows<AccountFailure> { other.complete("bia", "123456") }.code)
    }

    @Test
    fun `sign-in ignores username case and every failure is the same error`() {
        fixture.authentication.logout(fixture.setup.complete("Ana", "123456").token)
        fixture.management.create("bia", "secret", "reader").also { fixture.management.setDisabled(it.id, true) }
        val session = fixture.authentication.login("ANA", "123456", "client")
        assertEquals("Ana", session.user.username.value)
        assertEquals(43, session.token.length)
        val stored =
            fixture.accounts.sessions.keys
                .single()
        assertNotEquals(session.token, stored)
        assertEquals(AuthenticationService.hash(session.token), stored)
        listOf("ana" to "wrong", "nobody" to "123456", "bia" to "secret", "not valid!" to "123456").forEach { (name, password) ->
            assertEquals(
                AccountFailure.INVALID_CREDENTIALS,
                assertThrows<AccountFailure> { fixture.authentication.login(name, password, "client-$name") }.code,
            )
        }
        assertEquals(1, fixture.accounts.sessions.size)
    }

    @Test
    fun `sessions slide, renew at most hourly and expire after thirty idle days`() {
        val issued = fixture.setup.complete("ana", "123456")
        val first = fixture.authentication.resolve(issued.token)!!
        assertFalse(first.renewed)
        assertEquals(issued.expiresAt, first.expiresAt)

        fixture.clock.advance(AuthenticationService.RENEW_INTERVAL_MS - 1)
        assertFalse(fixture.authentication.resolve(issued.token)!!.renewed)
        fixture.clock.advance(1)
        val renewed = fixture.authentication.resolve(issued.token)!!
        assertTrue(renewed.renewed)
        assertEquals(fixture.clock.now + AuthenticationService.SESSION_LIFETIME_MS, renewed.expiresAt)
        assertFalse(fixture.authentication.resolve(issued.token)!!.renewed)

        fixture.clock.advance(AuthenticationService.SESSION_LIFETIME_MS)
        assertNull(fixture.authentication.resolve(issued.token))
        assertTrue(fixture.accounts.sessions.isEmpty())
    }

    @Test
    fun `resolution reads the role and state again and rejects unknown tokens`() {
        val admin = fixture.setup.complete("ana", "123456")
        val curator = fixture.management.create("bia", "secret", "curator")
        val session = fixture.authentication.login("bia", "secret", "client")
        fixture.management.changeRole(curator.id, "reader")
        assertEquals(
            UserRole.READER,
            fixture.authentication
                .resolve(session.token)
                ?.user
                ?.role,
        )
        val hash = fixture.authentication.resolve(session.token)!!.tokenHash
        assertEquals(UserRole.READER, fixture.authentication.current(hash)?.role)

        fixture.management.setDisabled(curator.id, true)
        assertNull(fixture.authentication.resolve(session.token))
        assertNull(fixture.authentication.current(hash))
        listOf(null, "", "x".repeat(43), admin.token.dropLast(1), "${admin.token}=").forEach {
            assertNull(fixture.authentication.resolve(it))
        }
        assertNotNull(fixture.authentication.resolve(admin.token))
    }

    @Test
    fun `logout ends only that session`() {
        val admin = fixture.setup.complete("ana", "123456")
        val other = fixture.authentication.login("ana", "123456", "client")
        fixture.authentication.logout(admin.token)
        fixture.authentication.logout("garbage")
        fixture.authentication.logout(null)
        assertNull(fixture.authentication.resolve(admin.token))
        assertNotNull(fixture.authentication.resolve(other.token))
    }

    @Test
    fun `repeated failures throttle the username even with the right password`() {
        fixture.setup.complete("ana", "123456")
        repeat(LoginThrottle.FREE_FAILURES) {
            assertEquals(
                AccountFailure.INVALID_CREDENTIALS,
                assertThrows<AccountFailure> { fixture.authentication.login("ana", "wrong", "client-$it") }.code,
            )
        }
        val throttled = assertThrows<AccountFailure> { fixture.authentication.login("ANA", "123456", "elsewhere") }
        assertEquals(AccountFailure.TOO_MANY_ATTEMPTS, throttled.code)
        assertEquals(1, throttled.retryAfterSeconds)
        fixture.clock.advance(LoginThrottle.BASE_DELAY_MS)
        assertNotNull(fixture.authentication.login("ana", "123456", "elsewhere"))
        assertNotNull(fixture.authentication.login("ana", "123456", "elsewhere"))
    }

    private companion object {
        const val INVALID_USERNAME = "INVALID_USERNAME"
        const val INVALID_PASSWORD = "INVALID_PASSWORD"
    }
}
