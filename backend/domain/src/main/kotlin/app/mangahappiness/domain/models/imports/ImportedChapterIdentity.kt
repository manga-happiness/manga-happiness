package app.mangahappiness.domain.models.imports

/**
 * The chapter a platform manifest names: source, work, chapter and canonical number, when known, and
 * the platform chapter [key] of the installation that wrote it, when it had one.
 */
data class ImportedChapterIdentity(
    val sourceId: String,
    val mangaId: String,
    val chapterId: String,
    val number: String?,
    val key: String? = null,
)
