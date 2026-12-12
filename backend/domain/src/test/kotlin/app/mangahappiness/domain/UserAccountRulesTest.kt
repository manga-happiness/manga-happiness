package app.mangahappiness.domain

import app.mangahappiness.domain.models.user.PasswordPolicy
import app.mangahappiness.domain.models.user.User
import app.mangahappiness.domain.models.user.UserRole
import app.mangahappiness.domain.models.user.UserRuleViolation
import app.mangahappiness.domain.models.user.Username
import app.mangahappiness.domain.services.UserAdministrationBusinessService
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertDoesNotThrow
import org.junit.jupiter.api.assertThrows

class UserAccountRulesTest {
    @Test
    fun `roles are ordered reader, curator, admin`() {
        assertTrue(UserRole.ADMIN.includes(UserRole.CURATOR))
        assertTrue(UserRole.CURATOR.includes(UserRole.READER))
        assertTrue(UserRole.READER.includes(UserRole.READER))
        assertFalse(UserRole.READER.includes(UserRole.CURATOR))
        assertFalse(UserRole.CURATOR.includes(UserRole.ADMIN))
        assertEquals(UserRole.CURATOR, UserRole.fromWire("curator"))
        assertEquals(UserRole.INVALID_ROLE, assertThrows<UserRuleViolation> { UserRole.fromWire("owner") }.code)
    }

    @Test
    fun `usernames are trimmed, bounded and compared without case`() {
        assertEquals("Ana", Username.parse("  Ana \t").value)
        assertEquals("a", Username.parse("a").value)
        assertEquals("a".repeat(64), Username.parse("a".repeat(64)).value)
        assertEquals("Ana.M_2-x", Username.parse("Ana.M_2-x").value)
        assertEquals(Username.parse("Ana"), Username.parse("ANA"))
        assertEquals("ana", Username.parse("AnA").key)
        listOf("", "   ", "a".repeat(65), "ana maria", "ana@home", "josé", "a/b").forEach {
            assertEquals(Username.INVALID_USERNAME, assertThrows<UserRuleViolation> { Username.parse(it) }.code, it)
        }
    }

    @Test
    fun `passwords need 6 to 256 characters and are never trimmed`() {
        assertDoesNotThrow { PasswordPolicy.validate("123456") }
        assertDoesNotThrow { PasswordPolicy.validate("x".repeat(256)) }
        assertDoesNotThrow { PasswordPolicy.validate("  ab  ") }
        assertDoesNotThrow { PasswordPolicy.validate("😀".repeat(6)) }
        listOf("12345", "", "x".repeat(257), "😀".repeat(5)).forEach {
            assertEquals(PasswordPolicy.INVALID_PASSWORD, assertThrows<UserRuleViolation> { PasswordPolicy.validate(it) }.code)
        }
    }

    @Test
    fun `the last enabled administrator cannot be demoted, disabled or removed`() {
        val admin = user("1", UserRole.ADMIN)
        val curator = user("2", UserRole.CURATOR)
        val users = listOf(admin, curator)
        listOf(admin.copy(role = UserRole.CURATOR), admin.copy(disabled = true), null).forEach { after ->
            assertEquals(
                UserAdministrationBusinessService.LAST_ADMINISTRATOR,
                assertThrows<UserRuleViolation> { UserAdministrationBusinessService.requireActiveAdministrator(users, "1", after) }.code,
            )
        }
        assertDoesNotThrow { UserAdministrationBusinessService.requireActiveAdministrator(users, "2", null) }
        assertDoesNotThrow { UserAdministrationBusinessService.requireActiveAdministrator(users, "1", admin.copy(updatedAt = 2)) }
    }

    @Test
    fun `another enabled administrator allows the change`() {
        val users = listOf(user("1", UserRole.ADMIN), user("2", UserRole.ADMIN), user("3", UserRole.ADMIN, disabled = true))
        assertDoesNotThrow {
            UserAdministrationBusinessService.requireActiveAdministrator(users, "1", users[0].copy(role = UserRole.READER))
        }
        assertDoesNotThrow { UserAdministrationBusinessService.requireActiveAdministrator(users, "1", null) }
        assertThrows<UserRuleViolation> {
            UserAdministrationBusinessService.requireActiveAdministrator(users.drop(1), "2", users[1].copy(disabled = true))
        }
    }

    private fun user(
        id: String,
        role: UserRole,
        disabled: Boolean = false,
    ) = User(id, Username.parse("user$id"), role, disabled, 1, 1, 1)
}
