package app.mangahappiness.infrastructure.storage.exposed.tables

import org.jetbrains.exposed.v1.core.ReferenceOption
import org.jetbrains.exposed.v1.core.Table

/** The `chapters` table of the business schema. */
internal object ChaptersTable : Table("chapters") {
    val id = integer("id").autoIncrement()
    val sourceId = text("source_id")
    val mangaId = text("manga_id")
    val externalId = text("external_id")
    val referenceJson = text("reference_json")
    val name = text("name")
    val number = text("number").nullable()
    val uploadedAt = text("uploaded_at").nullable()
    val commentsUrl = text("comments_url").nullable()

    override val primaryKey = PrimaryKey(id)

    init {
        uniqueIndex(sourceId, mangaId, externalId)
        foreignKey(sourceId to MangasTable.sourceId, mangaId to MangasTable.externalId, onDelete = ReferenceOption.NO_ACTION)
    }
}
