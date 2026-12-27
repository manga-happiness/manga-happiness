CREATE TEMP TABLE business_schema_checks (valid INTEGER NOT NULL CHECK (valid = 1));

INSERT INTO business_schema_checks
SELECT count(*) = 95 AND count(*) FILTER (WHERE name IN (
    'settings', 'source_preferences', 'mangas', 'chapters', 'jobs', 'pages',
    'attempts', 'runtime_sessions', 'interventions', 'queue_events',
    'users', 'user_sessions', 'catalog_cache_settings',
    'source_repositories', 'source_offers', 'source_installations', 'source_operations',
    'source_admission_barriers', 'source_job_cleanup', 'server_library_entries', 'server_library_aliases', 'server_library_titles',
    'business_writer', 'challenge_solver_settings', 'server_library_covers', 'server_library_chapter_thumbnails',
    'reader_preferences', 'reader_work_preferences', 'chapter_progress', 'tracker_connections',
    'tracker_clients', 'secret_key_check', 'repository_headers',
    'tracker_links', 'tracker_operations', 'server_library_chapters', 'chapter_discoveries',
    'chapter_discovery_items', 'chapter_update_items', 'domain_events', 'server_categories', 'server_library_entry_categories', 'server_category_rules',
    'chapter_check_settings', 'chapter_check_runs', 'chapter_check_items', 'library_update_errors',
    'library_automation_settings', 'removal_rule_users', 'pending_removals',
    'webhooks', 'webhook_headers', 'webhook_events', 'webhook_deliveries', 'reading_api_keys',
    'chapter_import_sessions', 'chapter_import_items', 'chapter_import_settings',
    'repository_refresh_settings', 'user_library_entries', 'user_categories',
    'user_library_entry_categories', 'user_library_preferences', 'backup_settings',
    'mihon_import_sessions', 'mihon_import_works', 'mihon_import_credentials',
    'runner_settings', 'runner_releases', 'log_settings',
    'downloaded_chapters', 'output_removals', 'download_candidates', 'work_folders', 'work_folder_moves',
    'server_default_categories', 'user_default_categories', 'work_classification_settings', 'reading_history',
    'outbound_proxies', 'outbound_proxy_categories', 'source_proxy_modes', 'proxy_settings',
    'chapter_maintenance_runs', 'chapter_maintenance_run_categories', 'chapter_maintenance_items',
    'real_time_conversion_rules', 'real_time_conversion_rule_consumers', 'real_time_conversion_rule_sources',
    'real_time_conversion_settings', 'opds_settings', 'challenge_solvers', 'source_page_delivery',
    'known_devices', 'user_recovery_codes'
)) = 95
FROM sqlite_schema
WHERE type = 'table' AND name NOT IN ('sqlite_sequence', 'flyway_schema_history');

INSERT INTO business_schema_checks
SELECT NOT EXISTS (
    SELECT t.name
    FROM sqlite_schema AS t
    JOIN pragma_table_info(t.name) AS c
    WHERE t.type = 'table' AND t.name NOT IN ('sqlite_sequence', 'flyway_schema_history')
    GROUP BY t.name
    HAVING count(*) FILTER (WHERE c.pk > 0) <> 1
        OR count(*) FILTER (WHERE c.name = 'id' AND c.type = 'INTEGER' AND c.pk = 1) <> 1
);

INSERT INTO business_schema_checks
SELECT count(*) = 1 FROM pragma_index_list('jobs') WHERE name = 'unique_active_chapter' AND partial = 1 AND "unique" = 1
UNION ALL
SELECT count(*) = 1 FROM pragma_index_list('server_library_entries') WHERE name = 'server_unique_library_binding' AND partial = 1 AND "unique" = 1
UNION ALL
SELECT count(*) = 1 FROM pragma_index_list('chapter_maintenance_runs') WHERE name = 'one_active_chapter_maintenance' AND partial = 1 AND "unique" = 1;

INSERT INTO business_schema_checks
SELECT count(*) = 1 FROM pragma_index_list('source_operations')
WHERE name = 'one_active_source_operation' AND partial = 1 AND "unique" = 1;

INSERT INTO business_schema_checks
SELECT count(*) = 1 FROM settings WHERE id = 1 AND save_cbz = 1 AND split_tall = 1
UNION ALL
SELECT count(*) = 1 FROM catalog_cache_settings WHERE id = 1 AND search_ttl_minutes = 30 AND details_ttl_minutes = 30;

INSERT INTO business_schema_checks
SELECT count(*) = 1 FROM challenge_solver_settings WHERE id = 1 AND max_concurrent = 1;

INSERT INTO business_schema_checks
SELECT count(*) = 1 FROM pragma_foreign_key_list('jobs')
WHERE "table" = 'server_library_entries' AND "from" = 'library_id' AND on_delete = 'SET NULL'
UNION ALL
SELECT count(*) = 1 FROM pragma_foreign_key_list('server_library_covers')
WHERE "table" = 'server_library_entries' AND "from" = 'library_id' AND on_delete = 'CASCADE'
UNION ALL
SELECT count(*) = 1 FROM pragma_index_list('server_library_covers') WHERE "unique" = 1 AND origin = 'u'
UNION ALL
SELECT count(*) = 1 FROM pragma_foreign_key_list('server_library_chapter_thumbnails')
WHERE "table" = 'server_library_entries' AND "from" = 'library_id' AND on_delete = 'CASCADE'
UNION ALL
SELECT count(*) = 1 FROM pragma_foreign_key_list('user_sessions')
WHERE "table" = 'users' AND "from" = 'user_id' AND on_delete = 'CASCADE'
UNION ALL
SELECT count(*) = 1 FROM pragma_foreign_key_list('reading_api_keys')
WHERE "table" = 'users' AND "from" = 'user_id' AND on_delete = 'CASCADE'
UNION ALL
SELECT count(*) = 1 FROM pragma_index_list('users') WHERE name = 'users_username_key' AND "unique" = 1
UNION ALL
SELECT count(*) = 2 FROM pragma_index_list('user_sessions') WHERE "unique" = 1 AND origin = 'u'
UNION ALL
SELECT count(*) = 1 FROM pragma_foreign_key_list('reader_preferences')
WHERE "table" = 'users' AND "from" = 'user_id' AND on_delete = 'CASCADE'
UNION ALL
SELECT count(*) = 1 FROM pragma_foreign_key_list('reader_work_preferences')
WHERE "table" = 'users' AND "from" = 'user_id' AND on_delete = 'CASCADE'
UNION ALL
SELECT count(*) = 1 FROM pragma_foreign_key_list('reader_work_preferences')
WHERE "table" = 'server_library_entries' AND "from" = 'library_id' AND on_delete = 'CASCADE'
UNION ALL
SELECT count(*) = 2 FROM pragma_index_list('reader_work_preferences')
WHERE name IN ('reader_work_preferences_library', 'reader_work_preferences_source') AND partial = 1 AND "unique" = 1
UNION ALL
SELECT count(*) = 1 FROM pragma_foreign_key_list('chapter_progress')
WHERE "table" = 'users' AND "from" = 'user_id' AND on_delete = 'CASCADE'
UNION ALL
SELECT count(*) = 1 FROM pragma_index_list('chapter_progress') WHERE name = 'chapter_progress_chapter' AND "unique" = 1
UNION ALL
SELECT count(*) = 1 FROM pragma_foreign_key_list('tracker_connections')
WHERE "table" = 'users' AND "from" = 'user_id' AND on_delete = 'CASCADE'
UNION ALL
SELECT count(*) = 1 FROM pragma_index_list('tracker_connections') WHERE name = 'tracker_connections_account' AND "unique" = 1
UNION ALL
SELECT count(*) = 1 FROM pragma_foreign_key_list('server_library_chapters')
WHERE "table" = 'server_library_entries' AND "from" = 'library_id' AND on_delete = 'CASCADE'
UNION ALL
SELECT count(*) = 1 FROM pragma_foreign_key_list('chapter_discoveries')
WHERE "table" = 'server_library_entries' AND "from" = 'library_id' AND on_delete = 'CASCADE'
UNION ALL
SELECT count(*) = 1 FROM pragma_foreign_key_list('chapter_discovery_items')
WHERE "table" = 'chapter_discoveries' AND "from" = 'discovery_id' AND on_delete = 'CASCADE'
UNION ALL
SELECT count(*) = 1 FROM pragma_foreign_key_list('server_library_entry_categories')
WHERE "table" = 'server_library_entries' AND "from" = 'library_id' AND on_delete = 'CASCADE'
UNION ALL
SELECT count(*) = 1 FROM pragma_foreign_key_list('server_library_entry_categories')
WHERE "table" = 'server_categories' AND "from" = 'category_id' AND on_delete = 'CASCADE'
UNION ALL
SELECT count(*) = 1 FROM pragma_foreign_key_list('server_category_rules')
WHERE "table" = 'server_categories' AND "from" = 'category_id' AND on_delete = 'CASCADE'
UNION ALL
SELECT count(*) = 1 FROM pragma_foreign_key_list('server_default_categories')
WHERE "table" = 'server_categories' AND "from" = 'category_id' AND on_delete = 'CASCADE'
UNION ALL
SELECT count(*) = 2 FROM pragma_foreign_key_list('user_default_categories')
WHERE "table" = 'user_categories' AND "from" IN ('user_id', 'category_id') AND on_delete = 'CASCADE'
UNION ALL
SELECT count(*) = 1 FROM chapter_check_settings WHERE id = 1 AND automatic_enabled = 1 AND cron_expression = '0 */12 * * *' AND skip_unread = 1 AND skip_hiatus = 1 AND fire_pending = 0
UNION ALL
SELECT count(*) = 1 FROM pragma_index_list('chapter_check_runs') WHERE name = 'one_running_chapter_check' AND partial = 1 AND "unique" = 1
UNION ALL
SELECT count(*) = 1 FROM pragma_table_info('server_library_entries') WHERE name = 'check_mode' AND "notnull" = 1

UNION ALL
SELECT count(*) = 1 FROM library_automation_settings
WHERE id = 1 AND download_new = 1 AND skip_duplicates = 1 AND remove_after_marked_read = 0 AND remove_after_reading = 'DISABLED'
UNION ALL
SELECT count(*) = 1 FROM pragma_foreign_key_list('removal_rule_users')
WHERE "table" = 'users' AND "from" = 'user_id' AND "to" = 'public_id' AND on_delete = 'CASCADE'
UNION ALL
SELECT count(*) = 1 FROM pragma_foreign_key_list('webhooks')
WHERE "table" = 'users' AND "from" = 'user_id' AND "to" = 'public_id' AND on_delete = 'CASCADE'
UNION ALL
SELECT count(*) = 1 FROM pragma_foreign_key_list('webhook_headers')
WHERE "table" = 'webhooks' AND "from" = 'webhook_id' AND on_delete = 'CASCADE'
UNION ALL
SELECT count(*) = 1 FROM pragma_index_list('webhook_deliveries') WHERE name = 'webhook_deliveries_event' AND partial = 1 AND "unique" = 1
UNION ALL
SELECT count(*) = 0 FROM pragma_foreign_key_check();

-- Jobs keep no output: the downloaded chapters link chapters to their files, unique by key or identity.
INSERT INTO business_schema_checks
SELECT count(*) = 0 FROM pragma_table_info('jobs') WHERE name IN ('output_path', 'output_removed_at')
UNION ALL
SELECT count(*) = 1 FROM pragma_index_list('downloaded_chapters') WHERE name = 'downloaded_chapters_key' AND partial = 1 AND "unique" = 1
UNION ALL
SELECT count(*) = 1 FROM pragma_index_list('downloaded_chapters') WHERE name = 'downloaded_chapters_identity' AND partial = 1 AND "unique" = 1
UNION ALL
SELECT count(*) = 1 FROM pragma_foreign_key_list('downloaded_chapters')
WHERE "table" = 'server_library_entries' AND "from" = 'library_id' AND on_delete = 'RESTRICT';

INSERT INTO business_schema_checks
SELECT count(*) = 1 FROM pragma_table_info('jobs')
WHERE name = 'chapter_number' AND type = 'TEXT' AND "notnull" = 0 AND dflt_value IS NULL
UNION ALL
SELECT count(*) = 1 FROM pragma_table_info('jobs')
WHERE name = 'origin' AND type = 'TEXT' AND "notnull" = 1 AND dflt_value = '''MANUAL'''
UNION ALL
SELECT count(*) = 1 FROM pragma_index_list('server_library_chapters') WHERE "unique" = 1 AND origin = 'u';

-- Chapter keys stay nullable, so an older server still writes rows without them.
INSERT INTO business_schema_checks
SELECT count(*) = 4 FROM (
    SELECT 1 FROM pragma_table_info('server_library_chapters') WHERE name = 'chapter_key' AND type = 'TEXT' AND "notnull" = 0
    UNION ALL
    SELECT 1 FROM pragma_table_info('jobs') WHERE name = 'chapter_key' AND type = 'TEXT' AND "notnull" = 0
    UNION ALL
    SELECT 1 FROM pragma_table_info('chapter_progress') WHERE name = 'chapter_key' AND type = 'TEXT' AND "notnull" = 0
    UNION ALL
    SELECT 1 FROM pragma_table_info('pending_removals') WHERE name = 'chapter_key' AND type = 'TEXT' AND "notnull" = 0
)
UNION ALL
SELECT count(*) = 1 FROM pragma_table_info('chapter_import_items') WHERE name = 'detected_chapter_key' AND "notnull" = 0
UNION ALL
SELECT count(*) = 1 FROM pragma_index_list('server_library_chapters') WHERE name = 'server_library_chapters_key';

-- The repository refresh starts daily and without a run.
INSERT INTO business_schema_checks
SELECT count(*) = 1 FROM repository_refresh_settings
WHERE id = 1 AND interval_hours = 24 AND last_scheduled_at IS NULL AND last_origin IS NULL;

-- Chapter import sessions go with their owner, items with their session; the upload
-- limits start at the shipped defaults.
INSERT INTO business_schema_checks
SELECT count(*) = 1 FROM chapter_import_settings
WHERE id = 1 AND max_file_bytes = 2147483648 AND max_session_bytes = 21474836480 AND max_files = 20000
UNION ALL
SELECT count(*) = 1 FROM pragma_foreign_key_list('chapter_import_sessions')
WHERE "table" = 'users' AND "from" = 'owner_id' AND "to" = 'public_id' AND on_delete = 'CASCADE'
UNION ALL
SELECT count(*) = 1 FROM pragma_foreign_key_list('chapter_import_items')
WHERE "table" = 'chapter_import_sessions' AND "from" = 'session_id' AND "to" = 'public_id' AND on_delete = 'CASCADE';

-- The log buffer starts at 4 MiB.
INSERT INTO business_schema_checks
SELECT count(*) = 1 FROM log_settings WHERE id = 1 AND buffer_megabytes = 4;

INSERT INTO business_schema_checks
SELECT count(*) = 1 FROM work_classification_settings WHERE id = 1 AND propagate_source_nsfw = 1;

DROP TABLE business_schema_checks;

INSERT INTO users (public_id, username, password_hash, role, created_at, updated_at, password_changed_at)
VALUES ('00000000-0000-0000-0000-000000000001', 'Ana', 'hash', 'admin', 1, 1, 1);
INSERT INTO users (public_id, username, password_hash, role, created_at, updated_at, password_changed_at)
VALUES ('00000000-0000-0000-0000-000000000002', 'bia', 'hash', 'reader', 1, 1, 1);
UPDATE users SET language = 'pt-br' WHERE username = 'Ana';
INSERT INTO user_sessions (public_id, token_hash, user_id, created_at, last_used_at, expires_at, absolute_expires_at)
SELECT printf('%032d', 1), printf('%064d', 1), id, 1, 1, 2, 2 FROM users WHERE username = 'Ana';
INSERT INTO user_sessions (public_id, token_hash, user_id, created_at, last_used_at, expires_at, absolute_expires_at)
SELECT printf('%032d', 2), printf('%064d', 2), id, 1, 1, 2, 2 FROM users WHERE username = 'bia';
INSERT INTO reader_preferences (user_id, mode, direction, double_page, double_page_start, fit, updated_at)
SELECT id, 'vertical', 'ltr', 1, 2, 'width', 1 FROM users WHERE username = 'Ana';
INSERT INTO reader_work_preferences (user_id, source_id, manga_id, mode, direction, double_page, double_page_start, fit, updated_at)
SELECT id, 'fixture', '42', 'paged', 'ltr', 0, 1, 'screen', 1 FROM users WHERE username = 'Ana';
INSERT INTO reader_preferences (user_id, mode, direction, double_page, double_page_start, fit, updated_at)
SELECT id, 'paged', 'rtl', 0, 1, 'screen', 1 FROM users WHERE username = 'bia';
INSERT INTO reader_work_preferences (user_id, source_id, manga_id, mode, direction, double_page, double_page_start, fit, updated_at)
SELECT id, 'fixture', '42', 'vertical', 'rtl', 0, 1, 'width', 1 FROM users WHERE username = 'bia';
INSERT INTO chapter_progress (user_id, source_id, manga_id, chapter_id, state, source_page, part, image_index, revision, updated_at)
SELECT id, 'fixture', '42', 'c-1', 'reading', 3, 2, 4, 1, 1 FROM users WHERE username = 'Ana';
INSERT INTO chapter_progress (user_id, source_id, manga_id, chapter_id, state, revision, updated_at)
SELECT id, 'fixture', '42', 'c-1', 'read', 1, 1 FROM users WHERE username = 'bia';
DELETE FROM users WHERE username = 'bia';
UPDATE settings SET save_cbz = 0, split_tall = 0 WHERE id = 1;
INSERT INTO source_preferences (source_id, values_json) VALUES ('fixture', '{"enabled":false}');
INSERT INTO queue_events (kind, created_at) VALUES ('fixture', 1);
