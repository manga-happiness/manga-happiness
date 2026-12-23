package app.mangahappiness.infrastructure.storage.exposed.tables

import org.jetbrains.exposed.v1.core.ReferenceOption
import org.jetbrains.exposed.v1.core.Table
import org.jetbrains.exposed.v1.core.isNotNull

/** The `work_folders` table of the business schema. */
internal object WorkFoldersTable : Table("work_folders") {
    val id = integer("id").autoIncrement()

    /** The library work of the folder; null for a source work outside the library. */
    val libraryId = text("library_id").references(ServerLibraryEntriesTable.libraryId, onDelete = ReferenceOption.CASCADE).nullable()
    val sourceId = text("source_id").nullable()
    val mangaId = text("manga_id").nullable()
    val name = text("name")

    /** The work name in the folder's name and in the `ComicInfo.xml` of its chapters. */
    val series = text("series")

    /** A rename a person asked for that is not finished. */
    val targetName = text("target_name").nullable()
    val targetSeries = text("target_series").nullable()

    override val primaryKey = PrimaryKey(id)

    init {
        uniqueIndex(name)
        index("work_folders_library", true, libraryId, filterCondition = { libraryId.isNotNull() })
        index("work_folders_source", true, sourceId, mangaId, filterCondition = { sourceId.isNotNull() })
    }
}
