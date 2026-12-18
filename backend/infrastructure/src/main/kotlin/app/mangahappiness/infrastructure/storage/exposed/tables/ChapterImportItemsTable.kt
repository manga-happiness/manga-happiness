package app.mangahappiness.infrastructure.storage.exposed.tables

import org.jetbrains.exposed.v1.core.ReferenceOption
import org.jetbrains.exposed.v1.core.Table

/** The `chapter_import_items` table of the business schema. */
internal object ChapterImportItemsTable : Table("chapter_import_items") {
    val id = integer("id").autoIncrement()
    val publicId = text("public_id")
    val sessionId = text("session_id").references(ChapterImportSessionsTable.publicId, onDelete = ReferenceOption.CASCADE)
    val position = integer("position")
    val path = text("path")
    val kind = text("kind")
    val bytes = long("bytes")
    val imageCount = integer("image_count")
    val invalidReason = text("invalid_reason").nullable()
    val detectedSourceId = text("detected_source_id").nullable()
    val detectedMangaId = text("detected_manga_id").nullable()
    val detectedChapterId = text("detected_chapter_id").nullable()
    val detectedNumber = text("detected_number").nullable()
    val comicSeries = text("comic_series").nullable()
    val comicNumber = text("comic_number").nullable()
    val folderTitle = text("folder_title").nullable()
    val chapterName = text("chapter_name")
    val suggestedLibraryId = text("suggested_library_id").nullable()
    val suggestionLayer = text("suggestion_layer").nullable()
    val libraryId = text("library_id").nullable()
    val chapterId = text("chapter_id").nullable()
    val assignedBy = text("assigned_by").nullable()
    val chapterChosen = integer("chapter_chosen")
    val marked = integer("marked")
    val outcome = text("outcome").nullable()
    val outcomeReason = text("outcome_reason").nullable()
    val jobId = text("job_id").nullable()
    val adoptionJobId = text("adoption_job_id").nullable()
    val detectedChapterKey = text("detected_chapter_key").nullable()
    val localChapter = integer("local_chapter")
    val localNumber = text("local_number").nullable()
    val localName = text("local_name").nullable()
    val comicTitle = text("comic_title").nullable()

    override val primaryKey = PrimaryKey(id)

    init {
        uniqueIndex(sessionId, path)
        uniqueIndex(sessionId, position)
        uniqueIndex(publicId)
        index("chapter_import_items_chapter", false, libraryId, chapterId)
    }
}
