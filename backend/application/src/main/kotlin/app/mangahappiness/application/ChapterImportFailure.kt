package app.mangahappiness.application

/**
 * Typed chapter import failures; [limit] is the published limit an upload exceeded, when one did.
 * A refusal by the space every pending import shares also carries the bytes the caller's drafts take
 * ([draftBytes]) and the bytes everything else pending takes ([otherBytes]).
 */
class ChapterImportFailure(
    val code: String,
    val limit: Long? = null,
    val draftBytes: Long? = null,
    val otherBytes: Long? = null,
) : RuntimeException("Chapter import: $code") {
    companion object {
        const val SESSION_NOT_FOUND = "IMPORT_SESSION_NOT_FOUND"
        const val INVALID_STATE = "IMPORT_INVALID_STATE"
        const val INVALID_PATH = "IMPORT_INVALID_PATH"
        const val NAME_TOO_LONG = "IMPORT_NAME_TOO_LONG"
        const val UNSUPPORTED_FILE = "IMPORT_UNSUPPORTED_FILE"
        const val FILE_TOO_LARGE = "IMPORT_FILE_TOO_LARGE"
        const val SESSION_TOO_LARGE = "IMPORT_SESSION_TOO_LARGE"
        const val TOO_MANY_FILES = "IMPORT_TOO_MANY_FILES"
        const val TOO_MANY_ITEMS = "IMPORT_TOO_MANY_ITEMS"
        const val NO_FILES = "IMPORT_NO_FILES"
        const val UPLOAD_INCOMPLETE = "IMPORT_UPLOAD_INCOMPLETE"
        const val ITEM_NOT_FOUND = "IMPORT_ITEM_NOT_FOUND"
        const val ITEM_INVALID = "IMPORT_ITEM_INVALID"
        const val WORK_NOT_IN_LIBRARY = "IMPORT_WORK_NOT_IN_LIBRARY"
        const val CHAPTER_NOT_IN_LIST = "IMPORT_CHAPTER_NOT_IN_LIST"
        const val INVALID_LOCAL_CHAPTER = "IMPORT_INVALID_LOCAL_CHAPTER"
        const val NO_SUGGESTION = "IMPORT_NO_SUGGESTION"
        const val NOT_CONFIRMABLE = "IMPORT_NOT_CONFIRMABLE"
        const val STORAGE_UNAVAILABLE = "IMPORT_STORAGE_UNAVAILABLE"
        const val INVALID_SETTINGS = "INVALID_IMPORT_SETTINGS"
        const val PENDING_SPACE_FULL = "IMPORT_PENDING_SPACE_FULL"
        const val QUEUE_CHANGED = "IMPORT_QUEUE_CHANGED"
        const val INVALID_PAGE = "IMPORT_INVALID_PAGE"
    }
}
