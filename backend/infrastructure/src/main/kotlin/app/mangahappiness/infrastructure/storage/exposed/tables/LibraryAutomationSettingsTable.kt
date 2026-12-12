package app.mangahappiness.infrastructure.storage.exposed.tables

import org.jetbrains.exposed.v1.core.Table

/** The `library_automation_settings` table of the business schema. */
internal object LibraryAutomationSettingsTable : Table("library_automation_settings") {
    val id = integer("id").autoIncrement()
    val downloadNew = integer("download_new")
    val skipDuplicates = integer("skip_duplicates")
    val removeAfterMarkedRead = integer("remove_after_marked_read")
    val removeAfterReading = text("remove_after_reading")
    val removeOffset = integer("remove_offset")
    val trackerMayRemove = integer("tracker_may_remove")
    val removeUnavailable = integer("remove_unavailable")
    val removalDisabledReason = text("removal_disabled_reason").nullable()

    val readaheadCount = integer("readahead_count")
    val readaheadOnline = integer("readahead_online")
    val readaheadSkipRead = integer("readahead_skip_read")

    override val primaryKey = PrimaryKey(id)
}
