package app.mangahappiness.domain.models.imports

/**
 * The library work and the chapter an item is imported into: a chapter of the work's durable list
 * ([chapterId]) or a [local] chapter the import creates because the source lists none. Neither is
 * set while the item only has a work; [chapterChosen] records that the user picked the chapter (or
 * the local one), so a later change of the number never overrides it.
 */
data class ImportAssignment(
    val libraryId: String,
    val chapterId: String?,
    val origin: AssignmentOrigin,
    val chapterChosen: Boolean = false,
    val local: LocalChapterDraft? = null,
) {
    init {
        require(chapterId == null || local == null) { "An item is imported into a listed chapter or a local one, not both" }
    }
}
