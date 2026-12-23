package app.mangahappiness.application.models

/** What moving a chapter's output found on the disk. */
enum class ChapterMove {
    /** The output is in its new place, now or since an interrupted move. */
    MOVED,

    /** Something that is not this output takes the new place; the output stays where it was. */
    OCCUPIED,

    /** The output is in neither place. */
    MISSING,
}
