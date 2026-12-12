package app.mangahappiness.infrastructure.storage.exposed.tables

import org.jetbrains.exposed.v1.core.Table

/** The `work_classification_settings` table of the business schema. */
internal object WorkClassificationSettingsTable : Table("work_classification_settings") {
    val id = integer("id").autoIncrement()
    val propagateSourceNsfw = bool("propagate_source_nsfw")

    override val primaryKey = PrimaryKey(id)
}
