package app.mangahappiness.application.models

/**
 * A download output found in the download folder by its manifest: its job, the chapter identity it
 * declares and the decision for it. A pending output has a stable [reason] and, when a canonical
 * number matches, a suggested chapter; an assigned one names the work and chapter chosen by hand.
 */
data class RestoreOutput(
    val jobId: String,
    val name: String,
    val sourceId: String?,
    val mangaId: String?,
    val chapterId: String?,
    val number: String?,
    val state: RestoreOutputState,
    val reason: String? = null,
    val libraryId: String? = null,
    val targetChapterId: String? = null,
    val suggestedLibraryId: String? = null,
    val suggestedChapterId: String? = null,
) {
    companion object {
        const val NO_IDENTITY = "NO_IDENTITY"
        const val SOURCE_NOT_RESTORED = "SOURCE_NOT_RESTORED"
        const val WORK_UNSELECTED = "WORK_UNSELECTED"
        const val SOURCE_CHANGED = "SOURCE_CHANGED"
        const val WORK_NOT_IN_BACKUP = "WORK_NOT_IN_BACKUP"

        /** The work was in the library and the restore removes it; its download is always deleted. */
        const val WORK_REMOVED = "WORK_REMOVED"
    }
}
