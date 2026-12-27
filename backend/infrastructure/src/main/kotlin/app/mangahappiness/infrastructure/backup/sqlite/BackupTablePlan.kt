package app.mangahappiness.infrastructure.backup.sqlite

import app.mangahappiness.domain.models.backup.BackupGroup

/** What a backup does with one table: keep it with its [group], always keep it, or always drop its rows. */
internal sealed interface BackupTableTreatment {
    /**
     * Kept only when the backup includes [group]. A restore replaces the table by [key], its stable
     * identity: rows absent from the backup are deleted (with their dependents), matching rows are
     * updated in place (keeping their numeric id and dependents) and new rows are inserted. Without a
     * key the table has no dependents outside its group and its rows are replaced as a whole.
     */
    data class Grouped(
        val group: BackupGroup,
        val key: List<String>? = null,
    ) : BackupTableTreatment

    /** Infrastructure every database needs (the writer row, the Flyway history). */
    data object Kept : BackupTableTreatment

    /** Sessions, runtime and execution state, history and anything that points at the runtime volume. */
    data object Excluded : BackupTableTreatment
}

/**
 * The declarative map of every business table to its backup treatment. A table missing here stops
 * the backup (and fails the coverage test), so a new migration cannot add data that silently leaks
 * into, or disappears from, backups.
 */
internal object BackupTablePlan {
    private fun grouped(group: BackupGroup) = BackupTableTreatment.Grouped(group)

    private fun keyed(
        group: BackupGroup,
        vararg key: String,
    ) = BackupTableTreatment.Grouped(group, key.toList())

    val tables: Map<String, BackupTableTreatment> =
        mapOf(
            "flyway_schema_history" to BackupTableTreatment.Kept,
            "business_writer" to BackupTableTreatment.Kept,
            // Configurações do servidor.
            "settings" to grouped(BackupGroup.SETTINGS),
            "catalog_cache_settings" to grouped(BackupGroup.SETTINGS),
            "challenge_solver_settings" to grouped(BackupGroup.SETTINGS),
            "runner_settings" to grouped(BackupGroup.SETTINGS),
            "challenge_solvers" to keyed(BackupGroup.SETTINGS, "stable_key"),
            "chapter_check_settings" to grouped(BackupGroup.SETTINGS),
            "library_automation_settings" to grouped(BackupGroup.SETTINGS),
            "chapter_import_settings" to grouped(BackupGroup.SETTINGS),
            "repository_refresh_settings" to grouped(BackupGroup.SETTINGS),
            "backup_settings" to grouped(BackupGroup.SETTINGS),
            "log_settings" to grouped(BackupGroup.SETTINGS),
            "work_classification_settings" to grouped(BackupGroup.SETTINGS),
            "tracker_clients" to grouped(BackupGroup.SETTINGS),
            "outbound_proxies" to keyed(BackupGroup.SETTINGS, "stable_key"),
            "outbound_proxy_categories" to grouped(BackupGroup.SETTINGS),
            "proxy_settings" to grouped(BackupGroup.SETTINGS),
            // Real-time conversion rules: consumers and filter formats follow their rule by its stable key.
            "real_time_conversion_rules" to keyed(BackupGroup.SETTINGS, "stable_key"),
            "real_time_conversion_rule_consumers" to grouped(BackupGroup.SETTINGS),
            "real_time_conversion_rule_sources" to grouped(BackupGroup.SETTINGS),
            "real_time_conversion_settings" to grouped(BackupGroup.SETTINGS),
            "opds_settings" to grouped(BackupGroup.SETTINGS),
            // Repositórios e fontes; installations travel as references in sources.json.
            "source_repositories" to keyed(BackupGroup.SOURCES, "external_id"),
            "source_offers" to grouped(BackupGroup.SOURCES),
            "source_preferences" to grouped(BackupGroup.SOURCES),
            "repository_headers" to grouped(BackupGroup.SOURCES),
            "source_installations" to BackupTableTreatment.Excluded,
            "source_proxy_modes" to keyed(BackupGroup.SOURCES, "source_id"),
            "source_page_delivery" to keyed(BackupGroup.SOURCES, "source_id"),
            "source_operations" to BackupTableTreatment.Excluded,
            "source_admission_barriers" to BackupTableTreatment.Excluded,
            "source_job_cleanup" to BackupTableTreatment.Excluded,
            // Runner releases are stored files of this server, like the installed packages.
            "runner_releases" to BackupTableTreatment.Excluded,
            // Biblioteca do servidor.
            "mangas" to grouped(BackupGroup.SERVER_LIBRARY),
            "chapters" to grouped(BackupGroup.SERVER_LIBRARY),
            "server_library_entries" to keyed(BackupGroup.SERVER_LIBRARY, "library_id"),
            "server_library_aliases" to grouped(BackupGroup.SERVER_LIBRARY),
            "server_library_titles" to grouped(BackupGroup.SERVER_LIBRARY),
            "server_library_chapters" to grouped(BackupGroup.SERVER_LIBRARY),
            // Categories are referenced by the default groups: their textual id is their stable key.
            "server_categories" to keyed(BackupGroup.SERVER_LIBRARY, "category_id"),
            "server_library_entry_categories" to grouped(BackupGroup.SERVER_LIBRARY),
            "server_category_rules" to grouped(BackupGroup.SERVER_LIBRARY),
            // Capas, with their files; a restore without the group keeps the current ones.
            "server_library_covers" to keyed(BackupGroup.COVERS, "library_id"),
            "server_library_chapter_thumbnails" to BackupTableTreatment.Excluded,
            // Categorias padrão do servidor.
            "server_default_categories" to grouped(BackupGroup.SERVER_DEFAULT_CATEGORIES),
            "chapter_discoveries" to BackupTableTreatment.Excluded,
            "chapter_discovery_items" to BackupTableTreatment.Excluded,
            "chapter_update_items" to BackupTableTreatment.Excluded,
            "chapter_check_runs" to BackupTableTreatment.Excluded,
            "chapter_check_items" to BackupTableTreatment.Excluded,
            "library_update_errors" to BackupTableTreatment.Excluded,
            // The folders on this server's disk, which a restore keeps using.
            "work_folders" to BackupTableTreatment.Excluded,
            "work_folder_moves" to BackupTableTreatment.Excluded,
            // Bibliotecas pessoais.
            "user_library_entries" to grouped(BackupGroup.PERSONAL_LIBRARIES),
            "user_categories" to keyed(BackupGroup.PERSONAL_LIBRARIES, "category_id"),
            "user_library_entry_categories" to grouped(BackupGroup.PERSONAL_LIBRARIES),
            "user_library_preferences" to grouped(BackupGroup.PERSONAL_LIBRARIES),
            // Categorias padrão pessoais.
            "user_default_categories" to grouped(BackupGroup.PERSONAL_DEFAULT_CATEGORIES),
            // Usuários, never their sessions or the key check of this server.
            "users" to keyed(BackupGroup.USERS, "public_id"),
            "user_sessions" to BackupTableTreatment.Excluded,
            // Browsers known to an account describe this server's visitors, like sessions.
            "known_devices" to BackupTableTreatment.Excluded,
            // Hashes of the second-factor recovery codes travel with their accounts; the TOTP secret is a secret.
            "user_recovery_codes" to grouped(BackupGroup.USERS),
            "secret_key_check" to BackupTableTreatment.Excluded,
            // Leitura.
            "chapter_progress" to grouped(BackupGroup.READING),
            "reading_history" to grouped(BackupGroup.READING),
            "reader_preferences" to grouped(BackupGroup.READING),
            "reader_work_preferences" to grouped(BackupGroup.READING),
            "removal_rule_users" to grouped(BackupGroup.READING),
            "pending_removals" to BackupTableTreatment.Excluded,
            // Trackers, without tokens (they are secrets).
            "tracker_connections" to keyed(BackupGroup.TRACKERS, "public_id"),
            "tracker_links" to keyed(BackupGroup.TRACKERS, "public_id"),
            "tracker_operations" to BackupTableTreatment.Excluded,
            // Webhooks, without header values (they are secrets).
            "webhooks" to keyed(BackupGroup.WEBHOOKS, "webhook_id"),
            "webhook_headers" to grouped(BackupGroup.WEBHOOKS),
            "webhook_events" to grouped(BackupGroup.WEBHOOKS),
            "webhook_deliveries" to BackupTableTreatment.Excluded,
            "domain_events" to BackupTableTreatment.Excluded,
            // Chaves da API de leitura.
            "reading_api_keys" to grouped(BackupGroup.READING_API_KEYS),
            // Registros de downloads.
            "jobs" to keyed(BackupGroup.DOWNLOAD_RECORDS, "external_id"),
            "pages" to grouped(BackupGroup.DOWNLOAD_RECORDS),
            "attempts" to grouped(BackupGroup.DOWNLOAD_RECORDS),
            "downloaded_chapters" to keyed(BackupGroup.DOWNLOAD_RECORDS, "download_id"),
            // Removals and candidates are execution state: a restore decides its own.
            "output_removals" to BackupTableTreatment.Excluded,
            "download_candidates" to BackupTableTreatment.Excluded,
            "queue_events" to BackupTableTreatment.Excluded,
            "runtime_sessions" to BackupTableTreatment.Excluded,
            "interventions" to BackupTableTreatment.Excluded,
            "chapter_import_sessions" to BackupTableTreatment.Excluded,
            "chapter_import_items" to BackupTableTreatment.Excluded,
            // Mihon imports are transient sessions; their file credentials never leave them.
            "mihon_import_sessions" to BackupTableTreatment.Excluded,
            "mihon_import_works" to BackupTableTreatment.Excluded,
            "mihon_import_credentials" to BackupTableTreatment.Excluded,
            // The chapter maintenance runs are execution state: a restore never creates or resumes one.
            "chapter_maintenance_runs" to BackupTableTreatment.Excluded,
            "chapter_maintenance_run_categories" to BackupTableTreatment.Excluded,
            "chapter_maintenance_items" to BackupTableTreatment.Excluded,
        )

    /** True when a backup with [groups] keeps the rows of [table]. */
    fun keeps(
        table: String,
        groups: Set<BackupGroup>,
    ): Boolean =
        when (val treatment = tables[table] ?: throw UnclassifiedTableException(table)) {
            BackupTableTreatment.Kept -> true
            BackupTableTreatment.Excluded -> false
            is BackupTableTreatment.Grouped -> treatment.group in groups
        }

    /** The names in [tables] the plan does not declare. */
    fun unclassified(tables: Collection<String>): List<String> = tables.filter { it !in this.tables }

    /** The tables of [group]. */
    fun tablesOf(group: BackupGroup): List<String> =
        tables.filterValues { it is BackupTableTreatment.Grouped && it.group == group }.keys.toList()

    /** The group of [table], or null when it belongs to none. */
    fun groupOf(table: String): BackupGroup? = (tables[table] as? BackupTableTreatment.Grouped)?.group

    /** The stable identity of [table], or null when a restore replaces it as a whole. */
    fun keyOf(table: String): List<String>? = (tables[table] as? BackupTableTreatment.Grouped)?.key
}

/** A table of the schema has no backup treatment; the backup stops instead of guessing. */
internal class UnclassifiedTableException(
    val table: String,
) : IllegalStateException("Table $table has no backup group")
