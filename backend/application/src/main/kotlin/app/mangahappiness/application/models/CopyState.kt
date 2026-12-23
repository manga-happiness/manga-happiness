package app.mangahappiness.application.models

/** What one copy of a downloaded chapter is, when the server chooses which copy stays. */
enum class CopyState {
    /** Every file has the size and SHA-256 its manifest declares. */
    INTACT,

    /** The files are there and do not match the manifest, or are not this chapter's. */
    DAMAGED,

    /** Nothing is at the recorded place. */
    MISSING,

    /** The storage did not let the files be read, which says nothing about them. */
    UNAVAILABLE,
}
