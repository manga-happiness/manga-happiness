package app.mangahappiness.application.services

import app.mangahappiness.application.AccountFailure
import app.mangahappiness.application.models.LanguagePreference
import app.mangahappiness.domain.models.user.UserRole
import app.mangahappiness.domain.models.user.UserRuleViolation
import app.mangahappiness.domain.services.UserAdministrationBusinessService
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

class UserManagementServiceTest {
    private val fixture = AccountsFixture()
    private val admin = fixture.setup.complete("Ana", "123456")
    private val users = fixture.management
    private val auth = fixture.authentication

    private fun violation(block: () -> Unit) = assertThrows<UserRuleViolation>(block).code

    private fun failure(block: () -> Unit) = assertThrows<AccountFailure>(block).code

    @Test
    fun `administrators create users who can sign in with their role`() {
        val reader = users.create("leitor", "123456", "reader")
        assertEquals(UserRole.READER, auth.login("LEITOR", "123456", "c").user.role)
        assertEquals(listOf("Ana", "leitor"), users.list().map { it.username.value })
        assertEquals(reader.id, users.list().last().id)
        assertEquals(AccountFailure.USERNAME_TAKEN, failure { users.create("ana", "123456", "curator") })
        assertEquals("INVALID_USERNAME", violation { users.create("a b", "123456", "reader") })
        assertEquals("INVALID_PASSWORD", violation { users.create("cora", "12345", "reader") })
        assertEquals(UserRole.INVALID_ROLE, violation { users.create("cora", "123456", "owner") })
        assertEquals(2, users.list().size)
    }

    @Test
    fun `the only administrator cannot demote, disable or remove themself`() {
        users.create("bia", "123456", "curator")
        listOf<() -> Unit>(
            { users.changeRole(admin.user.id, "curator") },
            { users.setDisabled(admin.user.id, true) },
            { users.remove(admin.user.id) },
        ).forEach { assertEquals(UserAdministrationBusinessService.LAST_ADMINISTRATOR, violation(it)) }
        assertEquals(UserRole.ADMIN, fixture.accounts.user(admin.user.id)?.role)
        assertNotNull(auth.resolve(admin.token))
    }

    @Test
    fun `with two administrators one can be demoted`() {
        val second = users.create("bia", "123456", "admin")
        assertEquals(UserRole.CURATOR, users.changeRole(admin.user.id, "curator").role)
        assertEquals(UserAdministrationBusinessService.LAST_ADMINISTRATOR, violation { users.remove(second.id) })
        assertEquals(UserRole.CURATOR, auth.resolve(admin.token)?.user?.role)
    }

    @Test
    fun `disabling ends sessions and refuses sign-in until re-enabled`() {
        val bia = users.create("bia", "123456", "curator")
        val session = auth.login("bia", "123456", "c")
        users.setDisabled(bia.id, true)
        assertNull(auth.resolve(session.token))
        assertEquals(AccountFailure.INVALID_CREDENTIALS, failure { auth.login("bia", "123456", "c") })
        users.setDisabled(bia.id, false)
        assertNotNull(auth.login("bia", "123456", "c"))
    }

    @Test
    fun `resetting a password ends that user's sessions and requires the new password`() {
        val bia = users.create("bia", "123456", "reader")
        val session = auth.login("bia", "123456", "c")
        assertEquals("INVALID_PASSWORD", violation { users.resetPassword(bia.id, "short") })
        users.resetPassword(bia.id, "novasenha", admin.user.id, auth.resolve(admin.token)!!.tokenHash)
        assertNull(auth.resolve(session.token))
        assertNotNull(auth.resolve(admin.token))
        assertEquals(AccountFailure.INVALID_CREDENTIALS, failure { auth.login("bia", "123456", "c") })
        assertNotNull(auth.login("bia", "novasenha", "c"))
    }

    @Test
    fun `administrators resetting their own password keep the session they act from`() {
        val other = auth.login("ana", "123456", "c")
        users.resetPassword(admin.user.id, "outrasenha", admin.user.id, auth.resolve(admin.token)!!.tokenHash)
        assertNotNull(auth.resolve(admin.token))
        assertNull(auth.resolve(other.token))
    }

    @Test
    fun `removing a user removes its sessions and unknown users are typed failures`() {
        val bia = users.create("bia", "123456", "reader")
        val session = auth.login("bia", "123456", "c")
        users.remove(bia.id)
        assertNull(auth.resolve(session.token))
        assertEquals(listOf(admin.user.id), users.list().map { it.id })
        assertEquals(AccountFailure.USER_NOT_FOUND, failure { users.remove(bia.id) })
        assertEquals(AccountFailure.USER_NOT_FOUND, failure { users.changeRole(bia.id, "admin") })
    }

    @Test
    fun `password changes need the current password and keep only the current session`() {
        val bia = users.create("bia", "123456", "reader")
        val current = auth.login("bia", "123456", "a")
        val other = auth.login("bia", "123456", "b")
        val currentHash = auth.resolve(current.token)!!.tokenHash
        assertEquals(
            AccountFailure.CURRENT_PASSWORD_INVALID,
            failure { fixture.account.changePassword(bia.id, currentHash, "wrong!", "novasenha") },
        )
        assertEquals("INVALID_PASSWORD", violation { fixture.account.changePassword(bia.id, currentHash, "123456", "12345") })
        assertNotNull(auth.resolve(other.token))
        fixture.account.changePassword(bia.id, currentHash, "123456", "novasenha")
        assertNotNull(auth.resolve(current.token))
        assertNull(auth.resolve(other.token))
        assertEquals(AccountFailure.INVALID_CREDENTIALS, failure { auth.login("bia", "123456", "c") })
        assertNotNull(auth.login("bia", "novasenha", "c"))
        assertEquals(
            "bia",
            fixture.account
                .profile(bia.id)
                .username.value,
        )
    }

    @Test
    fun `each user has an independent language that starts automatic`() {
        val bia = users.create("bia", "123456", "reader")
        assertEquals("auto", fixture.account.language(admin.user.id).language)
        assertEquals("auto", fixture.account.language(bia.id).language)
        fixture.account.saveLanguage(admin.user.id, LanguagePreference("en-us"))
        fixture.account.saveLanguage(bia.id, LanguagePreference("pt-br"))
        assertEquals("en-us", fixture.account.language(admin.user.id).language)
        assertEquals("pt-br", fixture.account.language(bia.id).language)
        assertTrue(runCatching { LanguagePreference("es-es") }.isFailure)
        assertEquals("pt-br", fixture.account.language(bia.id).language)
    }
}
