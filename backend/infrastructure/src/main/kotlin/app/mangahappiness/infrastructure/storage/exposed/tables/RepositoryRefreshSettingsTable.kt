package app.mangahappiness.infrastructure.storage.exposed.tables

import org.jetbrains.exposed.v1.core.Table

/** The `repository_refresh_settings` table of the business schema. */
internal object RepositoryRefreshSettingsTable : Table("repository_refresh_settings") {
    val id = integer("id").autoIncrement()
    val intervalHours = integer("interval_hours").nullable()
    val lastScheduledAt = long("last_scheduled_at").nullable()
    val lastOrigin = text("last_origin").nullable()
    val lastStartedAt = long("last_started_at").nullable()
    val lastFinishedAt = long("last_finished_at").nullable()
    val lastRefreshed = integer("last_refreshed").nullable()
    val lastFailed = integer("last_failed").nullable()
    val lastUpdatesAvailable = integer("last_updates_available").nullable()
    val updateSources = bool("update_sources")
    val updatesPending = bool("updates_pending")
    val lastUpdatesStarted = integer("last_updates_started")

    override val primaryKey = PrimaryKey(id)
}
