package app.mangahappiness.infrastructure.storage.exposed.tables

import org.jetbrains.exposed.v1.core.Table

/** The `backup_settings` table of the business schema: the automatic backup and the backup password. */
internal object BackupSettingsTable : Table("backup_settings") {
    val id = integer("id").autoIncrement()
    val groupsJson = text("groups_json")
    val intervalHours = integer("interval_hours")
    val usePassword = integer("use_password")
    val enabled = integer("enabled")
    val disabledReason = text("disabled_reason").nullable()
    val retention = integer("retention")
    val lastRunAt = long("last_run_at").nullable()
    val lastFailureCode = text("last_failure_code").nullable()
    val lastFailureAt = long("last_failure_at").nullable()
    val passwordSecret = text("password_secret").nullable()

    override val primaryKey = PrimaryKey(id)
}
