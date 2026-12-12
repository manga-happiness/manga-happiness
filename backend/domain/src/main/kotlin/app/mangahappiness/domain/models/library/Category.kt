package app.mangahappiness.domain.models.library

import java.util.Locale

/**
 * A category library works can belong to. Its name is trimmed, 1 to [MAX_NAME] characters without
 * control characters, unique without distinguishing case ([key]) and displayed as typed.
 */
data class Category(
    val id: String,
    val name: String,
) {
    val key: String get() = key(name)

    init {
        require(id.isNotBlank())
    }

    companion object {
        const val MAX_NAME = 64

        /** The validated name, or a [LibraryRuleViolation] with `INVALID_CATEGORY_NAME`. */
        fun name(raw: String): String {
            val trimmed = raw.trim()
            if (trimmed.isEmpty() || trimmed.length > MAX_NAME || trimmed.any { it.isISOControl() }) {
                throw LibraryRuleViolation(LibraryRuleViolation.INVALID_CATEGORY_NAME)
            }
            return trimmed
        }

        fun key(name: String): String = name.trim().lowercase(Locale.ROOT)
    }
}
