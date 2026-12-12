package app.mangahappiness.infrastructure.storage.exposed.tables

import org.jetbrains.exposed.v1.core.Table

/** The `mangas` table of the business schema. */
internal object MangasTable : Table("mangas") {
    val id = integer("id").autoIncrement()
    val sourceId = text("source_id")
    val externalId = text("external_id")
    val referenceJson = text("reference_json")
    val title = text("title")
    val coverUrl = text("cover_url").nullable()
    val description = text("description").nullable()
    val genresJson = text("genres_json")

    override val primaryKey = PrimaryKey(id)

    init {
        uniqueIndex(sourceId, externalId)
    }
}
