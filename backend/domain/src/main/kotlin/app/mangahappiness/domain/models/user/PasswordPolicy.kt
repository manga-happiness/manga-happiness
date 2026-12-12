package app.mangahappiness.domain.models.user

/**
 * Passwords need 6 to 256 characters and nothing else; they are never trimmed. The upper bound
 * only limits the hashing cost.
 */
object PasswordPolicy {
    const val MIN_LENGTH = 6
    const val MAX_LENGTH = 256
    const val INVALID_PASSWORD = "INVALID_PASSWORD"

    fun validate(password: String) {
        if (password.codePointCount(0, password.length) !in MIN_LENGTH..MAX_LENGTH) throw UserRuleViolation(INVALID_PASSWORD)
    }
}
