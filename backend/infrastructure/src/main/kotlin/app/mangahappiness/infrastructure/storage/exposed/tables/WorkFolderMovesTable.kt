package app.mangahappiness.infrastructure.storage.exposed.tables

import org.jetbrains.exposed.v1.core.ReferenceOption
import org.jetbrains.exposed.v1.core.Table

/** The `work_folder_moves` table of the business schema: the downloaded chapters waiting for a look at their folder. */
internal object WorkFolderMovesTable : Table("work_folder_moves") {
    val id = integer("id").autoIncrement()
    val downloadId = text("download_id").references(DownloadedChaptersTable.downloadId, onDelete = ReferenceOption.CASCADE)

    override val primaryKey = PrimaryKey(id)

    init {
        uniqueIndex(downloadId)
    }
}
