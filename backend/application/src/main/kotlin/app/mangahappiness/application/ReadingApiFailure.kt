package app.mangahappiness.application

/** Typed failures of the reading API; [code] is a stable public code documented in its contract. */
class ReadingApiFailure(
    val code: String,
) : RuntimeException("Reading API: $code") {
    companion object {
        const val INVALID_REQUEST = "INVALID_REQUEST"
        const val MANGA_NOT_FOUND = "MANGA_NOT_FOUND"
        const val COVER_NOT_FOUND = "COVER_NOT_FOUND"
        const val CHAPTER_NOT_FOUND = "CHAPTER_NOT_FOUND"
        const val PAGE_NOT_FOUND = "PAGE_NOT_FOUND"
        const val STALE_PAGE = "STALE_PAGE"
    }
}
