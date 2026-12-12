package app.mangahappiness.domain.models.library

/**
 * Automatic removal of downloaded files. [offset] is how many chapters before the one just read
 * the candidate is (0 is the chapter itself, up to 4, the fifth before the last). [users] are the
 * user IDs whose reading the rule waits for; [disabledReason] says why the rule was turned off
 * by the application (`USER_LIST_EMPTY`).
 */
data class AutomaticRemovalSettings(
    val afterMarkedRead: Boolean = false,
    val afterReading: RemovalMode = RemovalMode.DISABLED,
    val offset: Int = 0,
    val users: List<String> = emptyList(),
    val trackerMayRemove: Boolean = false,
    val removeUnavailable: Boolean = false,
    val disabledReason: String? = null,
) {
    init {
        if (offset !in 0..MAX_OFFSET) throw LibraryRuleViolation(LibraryRuleViolation.INVALID_AUTOMATION_SETTINGS)
        if (afterReading == RemovalMode.USERS && users.isEmpty()) {
            throw LibraryRuleViolation(LibraryRuleViolation.INVALID_AUTOMATION_SETTINGS)
        }
    }

    companion object {
        const val MAX_OFFSET = 4
        const val USER_LIST_EMPTY = "USER_LIST_EMPTY"
    }
}
