package app.mangahappiness.domain.models.backup

/**
 * A group of business data a backup may contain, by its stable public [id]. [requires] lists the
 * groups whose data a group depends on entirely, so a selection that includes a group without them
 * is invalid (Bibliotecas pessoais needs the server library and the accounts it belongs to; every
 * group kept per account needs [USERS]).
 */
enum class BackupGroup(
    val id: String,
    val requires: Set<String> = emptySet(),
) {
    SETTINGS("settings"),
    SOURCES("sources"),
    SERVER_LIBRARY("server-library"),

    /** The stored covers, the only group with files: it is chosen on purpose, never by default. */
    COVERS("covers", setOf("server-library")),
    SERVER_DEFAULT_CATEGORIES("server-default-categories", setOf("server-library")),
    PERSONAL_LIBRARIES("personal-libraries", setOf("server-library", "users")),
    PERSONAL_DEFAULT_CATEGORIES("personal-default-categories", setOf("personal-libraries", "users")),
    USERS("users"),
    READING("reading", setOf("users")),
    TRACKERS("trackers", setOf("users")),
    WEBHOOKS("webhooks", setOf("users")),
    READING_API_KEYS("reading-api-keys", setOf("users")),
    DOWNLOAD_RECORDS("download-records"),
    SECRETS("secrets"),
    ;

    /** The groups this group depends on. */
    fun prerequisites(): Set<BackupGroup> = requires.mapTo(mutableSetOf()) { id -> fromId(id) ?: error("Unknown group $id") }

    companion object {
        /** Every group with business data: a file with them all replaces the whole state, with or without covers. */
        val COMPLETE: Set<BackupGroup> = entries.toSet() - COVERS

        fun fromId(id: String): BackupGroup? = entries.firstOrNull { it.id == id }
    }
}
