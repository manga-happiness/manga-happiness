package app.mangahappiness.application.models

/** The outcome of checking a downloaded chapter's files against every SHA-256 of its manifest. */
enum class ChapterVerificationStatus {
    /** Every file has the size and SHA-256 its manifest declares. */
    VERIFIED,

    /** The output is readable, but some files no longer have the SHA-256 their manifest declares. */
    MISMATCH,

    /** The output is missing, foreign or no longer matches its manifest's structure: it is not read at all. */
    UNREADABLE,
}
