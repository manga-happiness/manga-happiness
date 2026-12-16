package app.mangahappiness.domain.models.library

/** Why a library run leaves a work out, as its log reports it. */
enum class CheckSkipReason {
    /** Its predicted date has not arrived yet. */
    NOT_DUE,

    /** An administrator turned its automatic updates off. */
    CHECKS_DISABLED,

    /** Its source is not installed and ready. */
    SOURCE_NOT_READY,

    /** The category whitelist or blacklist leaves it out. */
    CATEGORY,
    STATUS_COMPLETED,
    STATUS_CANCELLED,
    STATUS_HIATUS,

    /** Every account that follows it has unread chapters, or nobody follows it. */
    UNREAD_CHAPTERS,

    /** Nobody that follows it started reading it, or nobody follows it. */
    NOT_STARTED,
}
