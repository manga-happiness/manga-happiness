package app.mangahappiness.domain.models.library

data class ReadaheadSettings(
    val count: Int = 2,
    val includeOnline: Boolean = false,
    val skipRead: Boolean = true,
) {
    init {
        if (count !in COUNTS) throw LibraryRuleViolation(LibraryRuleViolation.INVALID_AUTOMATION_SETTINGS)
    }

    private companion object {
        val COUNTS = setOf(0, 1, 2, 5, 10)
    }
}
