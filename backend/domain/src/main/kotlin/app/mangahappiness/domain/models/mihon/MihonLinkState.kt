package app.mangahappiness.domain.models.mihon

/** What happened to a tracker link of the backup. */
enum class MihonLinkState {
    /** Selected and waiting for the confirmation or for a valid connection. */
    PENDING,
    CREATED,

    /** The work already had a link on that connection, which was kept. */
    KEPT_EXISTING,

    /** The user left this link out. */
    SKIPPED,
}
