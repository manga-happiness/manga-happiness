package app.mangahappiness.infrastructure.storage.exposed.tables

import org.jetbrains.exposed.v1.core.Table

/** The `output_removals` table of the business schema. */
internal object OutputRemovalsTable : Table("output_removals") {
    val id = integer("id").autoIncrement()
    val relativePath = text("relative_path")
    val downloadId = text("download_id")
    val reason = text("reason")
    val createdAt = long("created_at")

    override val primaryKey = PrimaryKey(id)

    init {
        uniqueIndex(relativePath, downloadId)
    }
}
