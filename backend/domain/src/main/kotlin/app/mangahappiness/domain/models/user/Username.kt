package app.mangahappiness.domain.models.user

import java.util.Locale

/**
 * A trimmed username of 1 to 64 letters, digits, `.`, `_` or `-`. The original casing is kept for
 * display; [key] compares usernames without distinguishing case.
 */
class Username private constructor(
    val value: String,
) {
    val key: String get() = value.lowercase(Locale.ROOT)

    override fun equals(other: Any?): Boolean = other is Username && other.key == key

    override fun hashCode(): Int = key.hashCode()

    override fun toString(): String = value

    companion object {
        const val MAX_LENGTH = 64
        const val INVALID_USERNAME = "INVALID_USERNAME"
        private val allowed = Regex("[A-Za-z0-9._-]{1,$MAX_LENGTH}")

        fun parse(raw: String): Username {
            val trimmed = raw.trim()
            if (!allowed.matches(trimmed)) throw UserRuleViolation(INVALID_USERNAME)
            return Username(trimmed)
        }
    }
}
