package app.mangahappiness.domain.models.apikey

/** A reading API key broke a rule; [code] is a stable public code. */
class ReadingApiKeyRuleViolation(
    val code: String,
) : RuntimeException("Reading API key rule: $code") {
    companion object {
        const val INVALID_NAME = "API_KEY_INVALID_NAME"
        const val INVALID_SCOPE = "API_KEY_INVALID_SCOPE"
        const val INVALID_AUTOMATION = "API_KEY_INVALID_AUTOMATION"
        const val INVALID_MEDIA_TYPE = "API_KEY_INVALID_MEDIA_TYPE"
    }
}
