package app.mangahappiness.infrastructure.storage.exposed.tables

import org.jetbrains.exposed.v1.core.Table

/** The `chapter_check_settings` table of the business schema. */
internal object ChapterCheckSettingsTable : Table("chapter_check_settings") {
    val id = integer("id").autoIncrement()
    val intervalHours = integer("interval_hours").nullable()
    val lastScheduledAt = long("last_scheduled_at").nullable()

    override val primaryKey = PrimaryKey(id)
}
