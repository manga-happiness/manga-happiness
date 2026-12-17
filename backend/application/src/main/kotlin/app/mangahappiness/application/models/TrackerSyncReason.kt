package app.mangahappiness.application.models

/** Why a tracker exchange changed a read counter, as the logs name it. */
enum class TrackerSyncReason(
    val wire: String,
) {
    /** A chapter completed in the reader, sent after reading. */
    CHAPTER_READ("chapter-read"),

    /** The periodic synchronization of the whole personal library. */
    AUTOMATIC_SYNC("automatic-sync"),

    /** Opening (or linking) a library work whose connection synchronizes on open. */
    SYNC_ON_OPEN("sync-on-open"),

    /** A chapter marked read or unread by hand. */
    MANUAL_MARK("manual-mark"),

    /** The list entry edited by hand in the tracker dialog. */
    MANUAL_EDIT("manual-edit"),
}
