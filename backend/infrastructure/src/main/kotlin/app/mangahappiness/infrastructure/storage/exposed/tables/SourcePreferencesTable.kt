package app.mangahappiness.infrastructure.storage.exposed.tables

import org.jetbrains.exposed.v1.core.Table

/** The `source_preferences` table of the business schema. */
internal object SourcePreferencesTable : Table("source_preferences") {
    val id = integer("id").autoIncrement()
    val sourceId = text("source_id")
    val valuesJson = text("values_json")

    override val primaryKey = PrimaryKey(id)

    init {
        uniqueIndex(sourceId)
    }
}
