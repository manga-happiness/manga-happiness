package app.mangahappiness.domain.models.imports

/**
 * One chapter to import: an uploaded archive or a folder of images at [path] (relative to the
 * upload), shown as received. An item with an [invalidReason] can never be marked. A suggestion
 * ([suggestedLibraryId] found through [suggestionLayer]) never becomes the [assignment] by itself.
 * [adoptionJobId] is the downloaded chapter an interrupted confirmation was creating, so it can be
 * reconciled (the name predates downloaded chapters).
 */
data class ChapterImportItem(
    val id: String,
    val sessionId: String,
    val position: Int,
    val path: String,
    val kind: ImportItemKind,
    val bytes: Long,
    val imageCount: Int = 0,
    val invalidReason: String? = null,
    val detection: ImportDetection,
    val suggestedLibraryId: String? = null,
    val suggestionLayer: SuggestionLayer? = null,
    val assignment: ImportAssignment? = null,
    val marked: Boolean = false,
    val result: ImportResult? = null,
    val adoptionJobId: String? = null,
) {
    val valid: Boolean get() = invalidReason == null

    /** Whether the item has a work and a chapter (listed or local) to import into. */
    val assigned: Boolean get() = assignment?.chapterId != null || assignment?.local != null
}
