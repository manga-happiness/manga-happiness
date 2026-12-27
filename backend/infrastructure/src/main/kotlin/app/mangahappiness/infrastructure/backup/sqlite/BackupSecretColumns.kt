package app.mangahappiness.infrastructure.backup.sqlite

/**
 * One encrypted column of the business schema. In a backup copy the column is always emptied
 * ([BLANK] for NOT NULL columns, NULL otherwise); with the secrets group its decrypted values leave
 * in `secrets.json` under the [label] of their row. [deleteWhenMissing] rows lose their meaning
 * without the value, so a restore without it deletes them.
 */
internal class BackupSecretColumn(
    val table: String,
    val keys: List<String>,
    val column: String,
    val notNull: Boolean,
    val deleteWhenMissing: Boolean,
    val label: (List<String?>) -> String,
)

internal object BackupSecretColumns {
    /** The placeholder of an emptied NOT NULL secret; it satisfies the `LIKE 'v1:%'` checks and never decrypts. */
    const val BLANK = "v1:"

    val all: List<BackupSecretColumn> =
        listOf(
            BackupSecretColumn("tracker_clients", listOf("provider"), "client_id", notNull = true, deleteWhenMissing = true) {
                "tracker-client:${it[0]}:id"
            },
            BackupSecretColumn("tracker_clients", listOf("provider"), "client_secret", notNull = false, deleteWhenMissing = false) {
                "tracker-client:${it[0]}:secret"
            },
            BackupSecretColumn("tracker_connections", listOf("public_id"), "access_token", notNull = true, deleteWhenMissing = true) {
                "tracker-connection:${it[0]}:access"
            },
            BackupSecretColumn("tracker_connections", listOf("public_id"), "refresh_token", notNull = false, deleteWhenMissing = false) {
                "tracker-connection:${it[0]}:refresh"
            },
            BackupSecretColumn("repository_headers", listOf("url"), "headers", notNull = true, deleteWhenMissing = true) {
                "repository-headers:${it[0]}"
            },
            BackupSecretColumn(
                "webhook_headers",
                listOf("webhook_id", "position"),
                "value_secret",
                notNull = true,
                deleteWhenMissing = true,
            ) {
                "webhook-header:${it[0]}:${it[1]}"
            },
            BackupSecretColumn("users", listOf("public_id"), "second_factor_secret", notNull = false, deleteWhenMissing = false) {
                "user:${it.single()}:second-factor"
            },
            BackupSecretColumn("backup_settings", listOf("id"), "password_secret", notNull = false, deleteWhenMissing = false) {
                "backup:password"
            },
            BackupSecretColumn("outbound_proxies", listOf("stable_key"), "credential", notNull = false, deleteWhenMissing = false) {
                "outbound_proxies:${it.single()}"
            },
            BackupSecretColumn("source_proxy_modes", listOf("source_id"), "credential", notNull = false, deleteWhenMissing = false) {
                "source_proxy_modes:${it.single()}"
            },
        )
}
