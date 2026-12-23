package app.mangahappiness.application

/** Typed failures of categories, library automation and webhooks; [code] is a stable public code. */
class AutomationFailure(
    val code: String,
) : RuntimeException("Library automation: $code") {
    companion object {
        const val CATEGORY_NOT_FOUND = "CATEGORY_NOT_FOUND"
        const val CATEGORY_NAME_TAKEN = "CATEGORY_NAME_TAKEN"
        const val LIBRARY_NOT_FOUND = "LIBRARY_NOT_FOUND"
        const val CHECK_ALREADY_RUNNING = "CHECK_ALREADY_RUNNING"
        const val CHECK_RUN_NOT_FOUND = "CHECK_RUN_NOT_FOUND"
        const val NOTHING_TO_RETRY = "NOTHING_TO_RETRY"
        const val REFRESH_ALREADY_RUNNING = "REFRESH_ALREADY_RUNNING"
        const val WEBHOOK_NOT_FOUND = "WEBHOOK_NOT_FOUND"
        const val DELIVERY_NOT_FOUND = "DELIVERY_NOT_FOUND"
    }
}
