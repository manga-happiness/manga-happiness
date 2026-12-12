package app.mangahappiness.infrastructure.storage.exposed.tables

import org.jetbrains.exposed.v1.core.Table

/** The `runner_settings` table of the business schema. */
internal object RunnerSettingsTable : Table("runner_settings") {
    val id = integer("id").autoIncrement()
    val idleMinutes = integer("idle_minutes")
    val recycleMegabytes = integer("recycle_megabytes").nullable()
    val workers = integer("workers")
    val solverIdleMinutes = integer("solver_idle_minutes")
    val flareSolverrUrl = text("flaresolverr_url").nullable()
    val flareSolverrTimeoutSeconds = integer("flaresolverr_timeout_seconds")
    val imageOverflowEnabled = integer("image_overflow_enabled")
    val imageOverflowQuotaMegabytes = integer("image_overflow_quota_megabytes")
    val stalledClientSeconds = integer("stalled_client_seconds")
    val updatePolicy = text("update_policy")
    val onlineImagesPerReading = integer("online_images_per_reading")

    override val primaryKey = PrimaryKey(id)
}
