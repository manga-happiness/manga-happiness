package app.mangahappiness.domain.models.imports

/**
 * The library work and the chapter of its durable list an item is imported into. [chapterId] is
 * null while no chapter of the work matches; [chapterChosen] records that the user picked the
 * chapter, so a later change of the number never overrides it.
 */
data class ImportAssignment(
    val libraryId: String,
    val chapterId: String?,
    val origin: AssignmentOrigin,
    val chapterChosen: Boolean = false,
)
