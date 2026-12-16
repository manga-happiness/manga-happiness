package app.mangahappiness.infrastructure.storage.exposed.tables

import org.jetbrains.exposed.v1.core.Table

/** The `chapter_check_settings` table of the business schema. */
internal object ChapterCheckSettingsTable : Table("chapter_check_settings") {
    val id = integer("id").autoIncrement()
    val automaticEnabled = bool("automatic_enabled")
    val cronExpression = text("cron_expression")
    val skipUnread = bool("skip_unread")
    val skipNotStarted = bool("skip_not_started")
    val skipCompleted = bool("skip_completed")
    val skipCancelled = bool("skip_cancelled")
    val skipHiatus = bool("skip_hiatus")
    val lastFireSlot = long("last_fire_slot").nullable()
    val firePending = bool("fire_pending")

    override val primaryKey = PrimaryKey(id)
}
