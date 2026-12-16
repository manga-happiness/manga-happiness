package app.mangahappiness.domain.models.library

/** A rule of categories or library automation was broken; [code] is a stable public code. */
class LibraryRuleViolation(
    val code: String,
) : RuntimeException("Library rule: $code") {
    companion object {
        const val INVALID_CATEGORY_NAME = "INVALID_CATEGORY_NAME"
        const val INVALID_AUTOMATION_SETTINGS = "INVALID_AUTOMATION_SETTINGS"
        const val INVALID_CRON = "INVALID_CRON"
        const val CRON_NEVER_FIRES = "CRON_NEVER_FIRES"
        const val CRON_TOO_FREQUENT = "CRON_TOO_FREQUENT"
    }
}
