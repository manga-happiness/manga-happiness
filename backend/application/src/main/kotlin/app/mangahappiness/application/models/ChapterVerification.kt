package app.mangahappiness.application.models

/**
 * A downloaded chapter checked against every SHA-256 of its manifest: its [pageCount] images, the
 * positions (from 1, in reading order) of those whose bytes differ, and whether its declared
 * `ComicInfo.xml` differs.
 */
data class ChapterVerification(
    val status: ChapterVerificationStatus,
    val pageCount: Int = 0,
    val mismatchedPages: List<Int> = emptyList(),
    val metadataMismatch: Boolean = false,
)
