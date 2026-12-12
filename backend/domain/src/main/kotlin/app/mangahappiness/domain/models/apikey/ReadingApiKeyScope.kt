package app.mangahappiness.domain.models.apikey

enum class ReadingApiKeyScope(
    val wire: String,
) {
    READING("reading"),
    OPDS("opds"),
    ;

    companion object {
        fun fromWire(value: String): ReadingApiKeyScope =
            entries.firstOrNull { it.wire == value }
                ?: throw ReadingApiKeyRuleViolation(ReadingApiKeyRuleViolation.INVALID_SCOPE)
    }
}
