-- Baseline of the business schema: the result of every migration up to the
-- consolidation of the history. Later changes add the next free version.

CREATE TABLE settings (
    id INTEGER PRIMARY KEY CHECK (id = 1),
    max_sources INTEGER NOT NULL CHECK (max_sources > 0),
    max_pages INTEGER NOT NULL CHECK (max_pages > 0),
    split_target INTEGER NOT NULL CHECK (split_target > 0),
    save_cbz INTEGER NOT NULL CHECK (save_cbz IN (0, 1)),
    split_tall INTEGER NOT NULL CHECK (split_tall IN (0, 1))
);

CREATE TABLE source_preferences (
    id INTEGER PRIMARY KEY CHECK (id BETWEEN 1 AND 2147483647),
    source_id TEXT NOT NULL UNIQUE,
    values_json TEXT NOT NULL
);

CREATE TABLE mangas (
    id INTEGER PRIMARY KEY CHECK (id BETWEEN 1 AND 2147483647),
    source_id TEXT NOT NULL,
    external_id TEXT NOT NULL,
    reference_json TEXT NOT NULL,
    title TEXT NOT NULL,
    cover_url TEXT,
    description TEXT,
    genres_json TEXT NOT NULL,
    UNIQUE (source_id, external_id)
);

CREATE TABLE jobs (
    id INTEGER PRIMARY KEY CHECK (id BETWEEN 1 AND 2147483647),
    external_id TEXT NOT NULL UNIQUE,
    source_id TEXT NOT NULL,
    manga_id TEXT NOT NULL,
    chapter_id TEXT NOT NULL,
    manga_title TEXT NOT NULL,
    chapter_name TEXT NOT NULL,
    reference_json TEXT NOT NULL,
    save_cbz INTEGER NOT NULL,
    split_tall INTEGER NOT NULL,
    split_target INTEGER NOT NULL,
    status TEXT NOT NULL,
    created_at INTEGER NOT NULL,
    updated_at INTEGER NOT NULL,
    operation_id TEXT,
    session_id TEXT,
    intervention_id TEXT,
    error_code TEXT,
    warning TEXT,
    output_path TEXT,
    source_page_count INTEGER NOT NULL DEFAULT 0,
    output_file_count INTEGER NOT NULL DEFAULT 0,
    revision INTEGER NOT NULL,
    failures INTEGER NOT NULL DEFAULT 0,
    next_attempt_at INTEGER NOT NULL DEFAULT 0,
    refresh_pages INTEGER NOT NULL DEFAULT 0,
    source_revision TEXT,
    library_id TEXT REFERENCES server_library_entries (library_id) ON DELETE SET NULL,
    manga_snapshot_json TEXT,
    output_removed_at INTEGER NULL,
    chapter_number TEXT NULL,
    discovery_id TEXT NULL,
    origin TEXT NOT NULL DEFAULT 'MANUAL' CHECK (origin IN ('MANUAL', 'AUTOMATIC', 'IMPORTED')),
    chapter_key TEXT NULL CHECK (chapter_key IS NULL OR length(chapter_key) = 36)
);
CREATE UNIQUE INDEX unique_active_chapter ON jobs (source_id, manga_id, chapter_id) WHERE status NOT IN ('COMPLETED', 'COMPLETED_WITH_WARNING', 'FAILED', 'CANCELLED');
CREATE INDEX jobs_chapter_number ON jobs (source_id, manga_id, chapter_number);
CREATE INDEX jobs_chapter_key ON jobs (library_id, chapter_key);

CREATE TABLE pages (
    id INTEGER PRIMARY KEY CHECK (id BETWEEN 1 AND 2147483647),
    job_id TEXT NOT NULL REFERENCES jobs (external_id) ON DELETE CASCADE,
    external_id TEXT NOT NULL,
    source_index INTEGER NOT NULL,
    reference_json TEXT NOT NULL,
    status TEXT NOT NULL,
    attempts INTEGER NOT NULL DEFAULT 0,
    operation_id TEXT,
    lease_owner TEXT,
    lease_expires_at INTEGER,
    file_name TEXT,
    content_type TEXT,
    bytes INTEGER,
    checksum TEXT,
    error_code TEXT,
    next_attempt_at INTEGER NOT NULL DEFAULT 0,
    UNIQUE (job_id, external_id),
    UNIQUE (job_id, source_index)
);

CREATE TABLE attempts (
    id INTEGER PRIMARY KEY CHECK (id BETWEEN 1 AND 2147483647),
    external_id TEXT NOT NULL UNIQUE,
    job_id TEXT NOT NULL,
    page_id TEXT NOT NULL,
    operation_id TEXT NOT NULL,
    started_at INTEGER NOT NULL,
    expires_at INTEGER NOT NULL,
    status TEXT NOT NULL,
    FOREIGN KEY (job_id, page_id) REFERENCES pages (job_id, external_id) ON DELETE CASCADE
);

CREATE TABLE runtime_sessions (
    id INTEGER PRIMARY KEY CHECK (id BETWEEN 1 AND 2147483647),
    external_id TEXT NOT NULL UNIQUE,
    source_id TEXT NOT NULL,
    generation INTEGER NOT NULL,
    revision INTEGER NOT NULL,
    status TEXT NOT NULL,
    source_revision TEXT
);

CREATE TABLE interventions (
    id INTEGER PRIMARY KEY CHECK (id BETWEEN 1 AND 2147483647),
    external_id TEXT NOT NULL UNIQUE,
    session_id TEXT NOT NULL,
    source_id TEXT NOT NULL,
    state TEXT NOT NULL,
    reason TEXT NOT NULL,
    operations_json TEXT NOT NULL,
    revision INTEGER NOT NULL,
    updated_at INTEGER NOT NULL,
    browser_available INTEGER NOT NULL DEFAULT 0,
    source_revision TEXT
);

CREATE TABLE queue_events (
    id INTEGER PRIMARY KEY AUTOINCREMENT CHECK (id BETWEEN 1 AND 2147483647),
    kind TEXT NOT NULL,
    job_id TEXT,
    created_at INTEGER NOT NULL
);

CREATE TABLE chapters (
    id INTEGER PRIMARY KEY CHECK (id BETWEEN 1 AND 2147483647),
    source_id TEXT NOT NULL,
    manga_id TEXT NOT NULL,
    external_id TEXT NOT NULL,
    reference_json TEXT NOT NULL,
    name TEXT NOT NULL,
    number TEXT,
    uploaded_at TEXT,
    UNIQUE (source_id, manga_id, external_id),
    FOREIGN KEY (source_id, manga_id) REFERENCES mangas (source_id, external_id)
);

CREATE TABLE catalog_cache_settings (
    id INTEGER PRIMARY KEY CHECK (id = 1),
    search_ttl_minutes INTEGER NOT NULL CHECK (search_ttl_minutes > 0),
    details_ttl_minutes INTEGER NOT NULL CHECK (details_ttl_minutes > 0)
);

CREATE TABLE source_repositories (
    id INTEGER PRIMARY KEY CHECK (id BETWEEN 1 AND 2147483647),
    external_id TEXT NOT NULL UNIQUE,
    url TEXT NOT NULL UNIQUE,
    created_at INTEGER NOT NULL,
    revision INTEGER NOT NULL,
    query_revision INTEGER NOT NULL DEFAULT 0,
    catalog_revision INTEGER NOT NULL DEFAULT 0,
    last_attempt_at INTEGER,
    last_success_at INTEGER,
    error_code TEXT,
    name TEXT,
    previous_urls_json TEXT NOT NULL DEFAULT '[]',
    CHECK (catalog_revision <= query_revision)
);

CREATE TABLE source_offers (
    id INTEGER PRIMARY KEY CHECK (id BETWEEN 1 AND 2147483647),
    external_id TEXT NOT NULL UNIQUE,
    repository_id TEXT NOT NULL REFERENCES source_repositories (external_id) ON DELETE CASCADE,
    source_id TEXT NOT NULL,
    catalog_revision INTEGER NOT NULL,
    obtained_at INTEGER NOT NULL,
    package_json TEXT NOT NULL,
    UNIQUE (repository_id, source_id)
);

CREATE TABLE source_installations (
    id INTEGER PRIMARY KEY CHECK (id BETWEEN 1 AND 2147483647),
    source_id TEXT NOT NULL UNIQUE,
    revision TEXT NOT NULL,
    repository_id TEXT REFERENCES source_repositories (external_id) ON DELETE SET NULL,
    origin_kind TEXT NOT NULL,
    origin_url TEXT,
    package_json TEXT NOT NULL,
    version TEXT NOT NULL,
    hash TEXT NOT NULL,
    installed_at INTEGER NOT NULL,
    status TEXT NOT NULL,
    operation_id TEXT,
    error_code TEXT
);
CREATE INDEX source_installations_package_hash ON source_installations (hash);

CREATE TABLE source_operations (
    id INTEGER PRIMARY KEY CHECK (id BETWEEN 1 AND 2147483647),
    external_id TEXT NOT NULL UNIQUE,
    source_id TEXT NOT NULL,
    kind TEXT NOT NULL,
    phase TEXT NOT NULL,
    expected_installation_revision TEXT,
    target_revision TEXT,
    target_json TEXT,
    repository_id TEXT REFERENCES source_repositories (external_id) ON DELETE SET NULL,
    origin_url TEXT,
    created_at INTEGER NOT NULL,
    updated_at INTEGER NOT NULL,
    revision INTEGER NOT NULL,
    prepared_hash TEXT,
    error_code TEXT,
    cancel_requested INTEGER NOT NULL DEFAULT 0,
    offer_id TEXT
);
CREATE UNIQUE INDEX one_active_source_operation ON source_operations (source_id) WHERE phase NOT IN ('SUCCEEDED', 'FAILED', 'CANCELLED');
CREATE INDEX source_operations_prepared_hash ON source_operations (prepared_hash) WHERE phase NOT IN ('SUCCEEDED', 'FAILED', 'CANCELLED');

CREATE TABLE source_admission_barriers (
    id INTEGER PRIMARY KEY CHECK (id BETWEEN 1 AND 2147483647),
    source_id TEXT NOT NULL UNIQUE,
    operation_id TEXT NOT NULL UNIQUE REFERENCES source_operations (external_id),
    kind TEXT NOT NULL
);

CREATE TABLE source_job_cleanup (
    id INTEGER PRIMARY KEY CHECK (id BETWEEN 1 AND 2147483647),
    operation_id TEXT NOT NULL REFERENCES source_operations (external_id),
    job_id TEXT NOT NULL REFERENCES jobs (external_id),
    cancelled_revision INTEGER NOT NULL,
    complete INTEGER NOT NULL DEFAULT 0,
    error_code TEXT,
    UNIQUE (operation_id, job_id)
);

CREATE TABLE server_library_entries (
    id INTEGER PRIMARY KEY CHECK (id BETWEEN 1 AND 2147483647),
    library_id TEXT NOT NULL UNIQUE,
    source_id TEXT,
    manga_id TEXT,
    binding_revision INTEGER NOT NULL,
    source_revision TEXT,
    added_at INTEGER NOT NULL,
    membership_revision TEXT NOT NULL,
    snapshot_json TEXT NOT NULL,
    obtained_at INTEGER NOT NULL,
    chapters_obtained_at INTEGER NULL,
    check_mode TEXT NOT NULL DEFAULT 'AUTO' CHECK (check_mode IN ('AUTO', 'FIXED', 'DISABLED')),
    check_fixed_days INTEGER NULL CHECK (check_fixed_days IS NULL OR check_fixed_days BETWEEN 1 AND 365),
    check_interval_days INTEGER NULL,
    next_check_at INTEGER NULL,
    removal_pending INTEGER NOT NULL DEFAULT 0 CHECK (removal_pending IN (0, 1)),
    CHECK ((source_id IS NULL) = (manga_id IS NULL))
);
CREATE UNIQUE INDEX server_unique_library_binding ON server_library_entries (source_id, manga_id) WHERE source_id IS NOT NULL;

CREATE TABLE server_library_aliases (
    id INTEGER PRIMARY KEY CHECK (id BETWEEN 1 AND 2147483647),
    source_id TEXT NOT NULL,
    manga_id TEXT NOT NULL,
    library_id TEXT NOT NULL REFERENCES server_library_entries (library_id) ON DELETE CASCADE,
    UNIQUE (source_id, manga_id)
);

CREATE TABLE business_writer (
    id INTEGER PRIMARY KEY CHECK (id = 1)
);

CREATE TABLE challenge_solver_settings (
    id INTEGER PRIMARY KEY CHECK (id = 1),
    max_concurrent INTEGER NOT NULL CHECK (max_concurrent BETWEEN 1 AND 8)
);

CREATE TABLE server_library_covers (
    id INTEGER PRIMARY KEY CHECK (id BETWEEN 1 AND 2147483647),
    library_id TEXT NOT NULL UNIQUE REFERENCES server_library_entries (library_id) ON DELETE CASCADE,
    sha256 TEXT NOT NULL CHECK (length(sha256) = 64),
    content_type TEXT NOT NULL,
    bytes INTEGER NOT NULL CHECK (bytes BETWEEN 1 AND 8388608),
    source_cover_url TEXT,
    stored_at INTEGER NOT NULL
);
CREATE INDEX server_library_covers_sha256 ON server_library_covers (sha256);

CREATE TABLE users (
    id INTEGER PRIMARY KEY CHECK (id BETWEEN 1 AND 2147483647),
    public_id TEXT NOT NULL UNIQUE CHECK (length(public_id) = 36),
    username TEXT NOT NULL CHECK (length(username) BETWEEN 1 AND 64),
    password_hash TEXT NOT NULL,
    role TEXT NOT NULL CHECK (role IN ('admin', 'curator', 'reader')),
    disabled INTEGER NOT NULL DEFAULT 0 CHECK (disabled IN (0, 1)),
    language TEXT NOT NULL DEFAULT 'auto' CHECK (language IN ('auto', 'pt-br', 'en-us')),
    created_at INTEGER NOT NULL,
    updated_at INTEGER NOT NULL,
    password_changed_at INTEGER NOT NULL
);
CREATE UNIQUE INDEX users_username_key ON users (lower(username));

CREATE TABLE user_sessions (
    id INTEGER PRIMARY KEY CHECK (id BETWEEN 1 AND 2147483647),
    token_hash TEXT NOT NULL UNIQUE CHECK (length(token_hash) = 64),
    user_id INTEGER NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    created_at INTEGER NOT NULL,
    last_used_at INTEGER NOT NULL,
    expires_at INTEGER NOT NULL
);
CREATE INDEX user_sessions_user ON user_sessions (user_id);

CREATE TABLE reader_preferences (
    id INTEGER PRIMARY KEY CHECK (id BETWEEN 1 AND 2147483647),
    user_id INTEGER NOT NULL UNIQUE REFERENCES users (id) ON DELETE CASCADE,
    mode TEXT NOT NULL CHECK (mode IN ('vertical', 'paged')),
    direction TEXT NOT NULL CHECK (direction IN ('ltr', 'rtl')),
    double_page INTEGER NOT NULL CHECK (double_page IN (0, 1)),
    double_page_start INTEGER NOT NULL CHECK (double_page_start BETWEEN 1 AND 100000),
    fit TEXT NOT NULL CHECK (fit IN ('width', 'screen')),
    updated_at INTEGER NOT NULL
);

CREATE TABLE reader_work_preferences (
    id INTEGER PRIMARY KEY CHECK (id BETWEEN 1 AND 2147483647),
    user_id INTEGER NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    library_id TEXT REFERENCES server_library_entries (library_id) ON DELETE CASCADE,
    source_id TEXT,
    manga_id TEXT,
    mode TEXT NOT NULL CHECK (mode IN ('vertical', 'paged')),
    direction TEXT NOT NULL CHECK (direction IN ('ltr', 'rtl')),
    double_page INTEGER NOT NULL CHECK (double_page IN (0, 1)),
    double_page_start INTEGER NOT NULL CHECK (double_page_start BETWEEN 1 AND 100000),
    fit TEXT NOT NULL CHECK (fit IN ('width', 'screen')),
    updated_at INTEGER NOT NULL,
    CHECK ((library_id IS NOT NULL AND source_id IS NULL AND manga_id IS NULL) OR (library_id IS NULL AND source_id IS NOT NULL AND manga_id IS NOT NULL AND length(source_id) > 0 AND length(manga_id) > 0))
);
CREATE UNIQUE INDEX reader_work_preferences_library ON reader_work_preferences (user_id, library_id) WHERE library_id IS NOT NULL;
CREATE UNIQUE INDEX reader_work_preferences_source ON reader_work_preferences (user_id, source_id, manga_id) WHERE library_id IS NULL;
CREATE INDEX reader_work_preferences_entry ON reader_work_preferences (library_id);

CREATE TABLE chapter_progress (
    id INTEGER PRIMARY KEY CHECK (id BETWEEN 1 AND 2147483647),
    user_id INTEGER NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    source_id TEXT NOT NULL CHECK (length(source_id) BETWEEN 1 AND 512),
    manga_id TEXT NOT NULL CHECK (length(manga_id) BETWEEN 1 AND 512),
    chapter_id TEXT NOT NULL CHECK (length(chapter_id) BETWEEN 1 AND 512),
    state TEXT NOT NULL CHECK (state IN ('reading', 'read', 'unread')),
    source_page INTEGER CHECK (source_page BETWEEN 0 AND 100000),
    part INTEGER CHECK (part BETWEEN 1 AND 100000),
    image_index INTEGER CHECK (image_index BETWEEN 0 AND 100000),
    revision INTEGER NOT NULL CHECK (revision >= 1),
    updated_at INTEGER NOT NULL,
    chapter_key TEXT NULL CHECK (chapter_key IS NULL OR length(chapter_key) = 36),
    CHECK ((state = 'reading' AND source_page IS NOT NULL AND part IS NOT NULL AND image_index IS NOT NULL) OR (state <> 'reading' AND source_page IS NULL AND part IS NULL AND image_index IS NULL))
);
CREATE UNIQUE INDEX chapter_progress_chapter ON chapter_progress (user_id, source_id, manga_id, chapter_id);
CREATE INDEX chapter_progress_work ON chapter_progress (source_id, manga_id);
CREATE INDEX chapter_progress_key ON chapter_progress (chapter_key);

CREATE TABLE secret_key_check (
    id INTEGER PRIMARY KEY CHECK (id = 1),
    check_value TEXT NOT NULL CHECK (check_value LIKE 'v1:%'),
    created_at INTEGER NOT NULL
);

CREATE TABLE tracker_clients (
    id INTEGER PRIMARY KEY CHECK (id BETWEEN 1 AND 2147483647),
    provider TEXT NOT NULL UNIQUE CHECK (provider IN ('myanimelist', 'anilist')),
    client_id TEXT NOT NULL CHECK (client_id LIKE 'v1:%'),
    client_secret TEXT CHECK (client_secret IS NULL OR client_secret LIKE 'v1:%'),
    updated_at INTEGER NOT NULL
);

CREATE TABLE tracker_connections (
    id INTEGER PRIMARY KEY CHECK (id BETWEEN 1 AND 2147483647),
    public_id TEXT NOT NULL UNIQUE CHECK (length(public_id) = 36),
    user_id INTEGER NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    provider TEXT NOT NULL CHECK (provider IN ('myanimelist', 'anilist', 'kitsu', 'komga')),
    account_id TEXT NOT NULL CHECK (length(account_id) BETWEEN 1 AND 256),
    account_name TEXT NOT NULL CHECK (length(account_name) <= 256),
    state TEXT NOT NULL CHECK (state IN ('connected', 'expired')),
    send_on_read INTEGER NOT NULL DEFAULT 1 CHECK (send_on_read IN (0, 1)),
    sync_on_open INTEGER NOT NULL DEFAULT 0 CHECK (sync_on_open IN (0, 1)),
    access_token TEXT NOT NULL CHECK (access_token LIKE 'v1:%'),
    refresh_token TEXT CHECK (refresh_token IS NULL OR refresh_token LIKE 'v1:%'),
    expires_at INTEGER,
    created_at INTEGER NOT NULL,
    updated_at INTEGER NOT NULL
);
CREATE UNIQUE INDEX tracker_connections_account ON tracker_connections (user_id, provider, account_id);

CREATE TABLE repository_headers (
    id INTEGER PRIMARY KEY CHECK (id BETWEEN 1 AND 2147483647),
    url TEXT NOT NULL UNIQUE CHECK (length(url) BETWEEN 1 AND 4096),
    headers TEXT NOT NULL CHECK (headers LIKE 'v1:%'),
    updated_at INTEGER NOT NULL
);

CREATE TABLE tracker_links (
    id INTEGER PRIMARY KEY CHECK (id BETWEEN 1 AND 2147483647),
    public_id TEXT NOT NULL UNIQUE CHECK (length(public_id) = 36),
    connection_id INTEGER NOT NULL REFERENCES tracker_connections (id) ON DELETE CASCADE,
    library_id TEXT REFERENCES server_library_entries (library_id) ON DELETE CASCADE,
    source_id TEXT,
    manga_id TEXT,
    remote_id TEXT NOT NULL CHECK (length(remote_id) BETWEEN 1 AND 256),
    remote_title TEXT NOT NULL CHECK (length(remote_title) BETWEEN 1 AND 1024),
    remote_url TEXT CHECK (remote_url IS NULL OR length(remote_url) BETWEEN 1 AND 2048),
    remote_chapters INTEGER CHECK (remote_chapters IS NULL OR remote_chapters >= 0),
    remote_progress INTEGER CHECK (remote_progress IS NULL OR remote_progress >= 0),
    revision INTEGER NOT NULL CHECK (revision >= 1),
    last_sync_at INTEGER,
    last_error TEXT CHECK (last_error IS NULL OR length(last_error) <= 128),
    created_at INTEGER NOT NULL,
    updated_at INTEGER NOT NULL,
    CHECK ((library_id IS NOT NULL AND source_id IS NULL AND manga_id IS NULL) OR (library_id IS NULL AND source_id IS NOT NULL AND manga_id IS NOT NULL AND length(source_id) > 0 AND length(manga_id) > 0))
);
CREATE UNIQUE INDEX tracker_links_library ON tracker_links (connection_id, library_id) WHERE library_id IS NOT NULL;
CREATE UNIQUE INDEX tracker_links_source ON tracker_links (connection_id, source_id, manga_id) WHERE library_id IS NULL;
CREATE INDEX tracker_links_entry ON tracker_links (library_id);

CREATE TABLE tracker_operations (
    id INTEGER PRIMARY KEY CHECK (id BETWEEN 1 AND 2147483647),
    link_id INTEGER NOT NULL UNIQUE REFERENCES tracker_links (id) ON DELETE CASCADE,
    link_revision INTEGER NOT NULL CHECK (link_revision >= 1),
    target_chapters INTEGER NOT NULL CHECK (target_chapters >= 0),
    attempts INTEGER NOT NULL DEFAULT 0 CHECK (attempts >= 0),
    next_attempt_at INTEGER NOT NULL,
    last_error TEXT CHECK (last_error IS NULL OR length(last_error) <= 128),
    created_at INTEGER NOT NULL,
    updated_at INTEGER NOT NULL,
    cap INTEGER NOT NULL DEFAULT 0 CHECK (cap IN (0, 1)),
    cap_bound INTEGER CHECK (cap_bound IS NULL OR cap_bound >= 0),
    manual INTEGER NOT NULL DEFAULT 0 CHECK (manual IN (0, 1))
);
CREATE INDEX tracker_operations_due ON tracker_operations (next_attempt_at);

CREATE TABLE server_library_chapters (
    id INTEGER PRIMARY KEY CHECK (id BETWEEN 1 AND 2147483647),
    library_id TEXT NOT NULL REFERENCES server_library_entries (library_id) ON DELETE CASCADE,
    chapter_id TEXT NOT NULL CHECK (length(chapter_id) BETWEEN 1 AND 512),
    chapter_json TEXT NOT NULL,
    number_canonical TEXT,
    position INTEGER NOT NULL CHECK (position >= 0),
    first_seen_at INTEGER NOT NULL,
    last_seen_at INTEGER NOT NULL,
    available_at_source INTEGER NOT NULL CHECK (available_at_source IN (0, 1)),
    superseded_by TEXT,
    chapter_key TEXT NULL CHECK (chapter_key IS NULL OR length(chapter_key) = 36),
    UNIQUE (library_id, chapter_id)
);
CREATE INDEX server_library_chapters_number ON server_library_chapters (library_id, number_canonical);
CREATE INDEX server_library_chapters_key ON server_library_chapters (library_id, chapter_key);

CREATE TABLE chapter_discoveries (
    id INTEGER PRIMARY KEY CHECK (id BETWEEN 1 AND 2147483647),
    discovery_id TEXT NOT NULL UNIQUE,
    library_id TEXT NOT NULL REFERENCES server_library_entries (library_id) ON DELETE CASCADE,
    origin TEXT NOT NULL CHECK (origin IN ('MANUAL', 'SCHEDULED')),
    run_id TEXT,
    discovered_at INTEGER NOT NULL,
    automation_state TEXT NOT NULL CHECK (automation_state IN ('PENDING', 'DONE'))
);
CREATE INDEX chapter_discoveries_pending ON chapter_discoveries (automation_state, discovered_at);

CREATE TABLE chapter_discovery_items (
    id INTEGER PRIMARY KEY CHECK (id BETWEEN 1 AND 2147483647),
    discovery_id TEXT NOT NULL REFERENCES chapter_discoveries (discovery_id) ON DELETE CASCADE,
    chapter_id TEXT NOT NULL,
    name TEXT NOT NULL,
    number TEXT,
    number_canonical TEXT,
    outcome TEXT CHECK (outcome IS NULL OR outcome IN ('ADMITTED', 'SKIPPED_DISABLED', 'SKIPPED_CATEGORY', 'SKIPPED_DUPLICATE', 'SKIPPED_SOURCE', 'FAILED')),
    job_id TEXT,
    UNIQUE (discovery_id, chapter_id)
);

CREATE TABLE server_categories (
    id INTEGER PRIMARY KEY CHECK (id BETWEEN 1 AND 2147483647),
    category_id TEXT NOT NULL UNIQUE,
    name TEXT NOT NULL CHECK (length(name) BETWEEN 1 AND 64),
    name_key TEXT NOT NULL UNIQUE,
    created_at INTEGER NOT NULL
);

CREATE TABLE server_library_entry_categories (
    id INTEGER PRIMARY KEY CHECK (id BETWEEN 1 AND 2147483647),
    library_id TEXT NOT NULL REFERENCES server_library_entries (library_id) ON DELETE CASCADE,
    category_id TEXT NOT NULL REFERENCES server_categories (category_id) ON DELETE CASCADE,
    UNIQUE (library_id, category_id)
);
CREATE INDEX server_library_entry_categories_category ON server_library_entry_categories (category_id);

CREATE TABLE server_category_rules (
    id INTEGER PRIMARY KEY CHECK (id BETWEEN 1 AND 2147483647),
    rule_key TEXT NOT NULL CHECK (length(rule_key) BETWEEN 1 AND 128),
    mode TEXT NOT NULL CHECK (mode IN ('INCLUDE', 'EXCLUDE')),
    category_id TEXT REFERENCES server_categories (category_id) ON DELETE CASCADE
);
CREATE INDEX server_category_rules_key ON server_category_rules (rule_key);

CREATE TABLE chapter_check_settings (
    id INTEGER PRIMARY KEY CHECK (id = 1),
    interval_hours INTEGER CHECK (interval_hours IS NULL OR interval_hours IN (12, 24, 48, 72, 168)),
    last_scheduled_at INTEGER
);

CREATE TABLE chapter_check_runs (
    id INTEGER PRIMARY KEY CHECK (id BETWEEN 1 AND 2147483647),
    run_id TEXT NOT NULL UNIQUE,
    origin TEXT NOT NULL CHECK (origin IN ('MANUAL', 'SCHEDULED')),
    library_id TEXT,
    state TEXT NOT NULL CHECK (state IN ('RUNNING', 'COMPLETED', 'INTERRUPTED')),
    started_at INTEGER NOT NULL,
    finished_at INTEGER
);
CREATE UNIQUE INDEX one_running_chapter_check ON chapter_check_runs (state) WHERE state = 'RUNNING';

CREATE TABLE chapter_check_items (
    id INTEGER PRIMARY KEY CHECK (id BETWEEN 1 AND 2147483647),
    run_id TEXT NOT NULL REFERENCES chapter_check_runs (run_id) ON DELETE CASCADE,
    library_id TEXT NOT NULL,
    title TEXT NOT NULL,
    source_id TEXT NOT NULL,
    outcome TEXT NOT NULL CHECK (outcome IN ('CHECKED', 'SKIPPED', 'FAILED')),
    reason TEXT,
    discovered INTEGER NOT NULL DEFAULT 0,
    checked_at INTEGER NOT NULL
);

CREATE TABLE library_automation_settings (
    id INTEGER PRIMARY KEY CHECK (id = 1),
    download_new INTEGER NOT NULL DEFAULT 1 CHECK (download_new IN (0, 1)),
    skip_duplicates INTEGER NOT NULL DEFAULT 1 CHECK (skip_duplicates IN (0, 1)),
    remove_after_marked_read INTEGER NOT NULL DEFAULT 0 CHECK (remove_after_marked_read IN (0, 1)),
    remove_after_reading TEXT NOT NULL DEFAULT 'DISABLED' CHECK (remove_after_reading IN ('DISABLED', 'USERS')),
    remove_offset INTEGER NOT NULL DEFAULT 0 CHECK (remove_offset BETWEEN 0 AND 4),
    tracker_may_remove INTEGER NOT NULL DEFAULT 0 CHECK (tracker_may_remove IN (0, 1)),
    remove_unavailable INTEGER NOT NULL DEFAULT 0 CHECK (remove_unavailable IN (0, 1)),
    removal_disabled_reason TEXT
);

CREATE TABLE removal_rule_users (
    id INTEGER PRIMARY KEY CHECK (id BETWEEN 1 AND 2147483647),
    user_id TEXT NOT NULL UNIQUE REFERENCES users (public_id) ON DELETE CASCADE
);

CREATE TABLE pending_removals (
    id INTEGER PRIMARY KEY CHECK (id BETWEEN 1 AND 2147483647),
    user_id TEXT NOT NULL REFERENCES users (public_id) ON DELETE CASCADE,
    source_id TEXT NOT NULL,
    manga_id TEXT NOT NULL,
    chapter_id TEXT NOT NULL,
    created_at INTEGER NOT NULL,
    touched_at INTEGER NOT NULL,
    chapter_key TEXT NULL CHECK (chapter_key IS NULL OR length(chapter_key) = 36),
    UNIQUE (user_id, source_id, manga_id, chapter_id)
);
CREATE INDEX pending_removals_key ON pending_removals (chapter_key);

CREATE TABLE webhooks (
    id INTEGER PRIMARY KEY CHECK (id BETWEEN 1 AND 2147483647),
    webhook_id TEXT NOT NULL UNIQUE,
    user_id TEXT NOT NULL REFERENCES users (public_id) ON DELETE CASCADE,
    name TEXT NOT NULL CHECK (length(name) BETWEEN 1 AND 100),
    enabled INTEGER NOT NULL CHECK (enabled IN (0, 1)),
    method TEXT NOT NULL CHECK (method IN ('GET', 'POST', 'PUT', 'PATCH', 'DELETE')),
    url_template TEXT NOT NULL CHECK (length(url_template) BETWEEN 1 AND 4096),
    body_template TEXT CHECK (body_template IS NULL OR length(body_template) <= 65536),
    created_at INTEGER NOT NULL,
    updated_at INTEGER NOT NULL
);
CREATE INDEX webhooks_user ON webhooks (user_id);

CREATE TABLE webhook_headers (
    id INTEGER PRIMARY KEY CHECK (id BETWEEN 1 AND 2147483647),
    webhook_id TEXT NOT NULL REFERENCES webhooks (webhook_id) ON DELETE CASCADE,
    position INTEGER NOT NULL CHECK (position BETWEEN 0 AND 31),
    name TEXT NOT NULL CHECK (length(name) BETWEEN 1 AND 128),
    value_secret TEXT NOT NULL CHECK (value_secret LIKE 'v1:%'),
    UNIQUE (webhook_id, position)
);

CREATE TABLE webhook_deliveries (
    id INTEGER PRIMARY KEY CHECK (id BETWEEN 1 AND 2147483647),
    delivery_id TEXT NOT NULL UNIQUE,
    webhook_id TEXT NOT NULL REFERENCES webhooks (webhook_id) ON DELETE CASCADE,
    event_id TEXT,
    kind TEXT NOT NULL,
    context_json TEXT NOT NULL,
    test INTEGER NOT NULL CHECK (test IN (0, 1)),
    state TEXT NOT NULL CHECK (state IN ('PENDING', 'IN_FLIGHT', 'SENT', 'FAILED')),
    attempts INTEGER NOT NULL,
    next_attempt_at INTEGER NOT NULL,
    http_status INTEGER,
    error_code TEXT,
    created_at INTEGER NOT NULL,
    updated_at INTEGER NOT NULL
);
CREATE UNIQUE INDEX webhook_deliveries_event ON webhook_deliveries (webhook_id, event_id) WHERE event_id IS NOT NULL;
CREATE INDEX webhook_deliveries_due ON webhook_deliveries (state, next_attempt_at);

CREATE TABLE reading_api_keys (
    id INTEGER PRIMARY KEY CHECK (id BETWEEN 1 AND 2147483647),
    key_id TEXT NOT NULL UNIQUE CHECK (length(key_id) = 36),
    user_id INTEGER NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    name TEXT NOT NULL CHECK (length(name) BETWEEN 1 AND 100),
    secret_hash TEXT NOT NULL UNIQUE CHECK (length(secret_hash) = 64),
    created_at INTEGER NOT NULL
);
CREATE INDEX reading_api_keys_user ON reading_api_keys (user_id);

CREATE TABLE chapter_import_sessions (
    id INTEGER PRIMARY KEY CHECK (id BETWEEN 1 AND 2147483647),
    public_id TEXT NOT NULL UNIQUE CHECK (length(public_id) = 36),
    owner_id TEXT NOT NULL REFERENCES users (public_id) ON DELETE CASCADE,
    state TEXT NOT NULL CHECK (state IN ('UPLOADING', 'ANALYZING', 'REVIEW', 'APPLYING', 'DONE', 'DISCARDED')),
    replace_existing INTEGER NOT NULL DEFAULT 0 CHECK (replace_existing IN (0, 1)),
    uploaded_files INTEGER NOT NULL DEFAULT 0 CHECK (uploaded_files >= 0),
    uploaded_bytes INTEGER NOT NULL DEFAULT 0 CHECK (uploaded_bytes >= 0),
    revision INTEGER NOT NULL DEFAULT 1 CHECK (revision >= 1),
    created_at INTEGER NOT NULL,
    updated_at INTEGER NOT NULL,
    expires_at INTEGER NOT NULL
);
CREATE INDEX chapter_import_sessions_owner ON chapter_import_sessions (owner_id, state);

CREATE TABLE chapter_import_items (
    id INTEGER PRIMARY KEY CHECK (id BETWEEN 1 AND 2147483647),
    public_id TEXT NOT NULL UNIQUE,
    session_id TEXT NOT NULL REFERENCES chapter_import_sessions (public_id) ON DELETE CASCADE,
    position INTEGER NOT NULL CHECK (position >= 0),
    path TEXT NOT NULL,
    kind TEXT NOT NULL CHECK (kind IN ('ARCHIVE', 'FOLDER')),
    bytes INTEGER NOT NULL CHECK (bytes >= 0),
    image_count INTEGER NOT NULL DEFAULT 0 CHECK (image_count >= 0),
    invalid_reason TEXT,
    detected_source_id TEXT,
    detected_manga_id TEXT,
    detected_chapter_id TEXT,
    detected_number TEXT,
    comic_series TEXT,
    comic_number TEXT,
    folder_title TEXT,
    chapter_name TEXT NOT NULL,
    suggested_library_id TEXT,
    suggestion_layer TEXT CHECK (suggestion_layer IN ('MANIFEST', 'COMIC_INFO', 'MIHON', 'NAME')),
    library_id TEXT,
    chapter_id TEXT,
    assigned_by TEXT CHECK (assigned_by IN ('MANIFEST', 'USER')),
    chapter_chosen INTEGER NOT NULL DEFAULT 0 CHECK (chapter_chosen IN (0, 1)),
    marked INTEGER NOT NULL DEFAULT 0 CHECK (marked IN (0, 1)),
    outcome TEXT CHECK (outcome IN ('IMPORTED', 'SKIPPED', 'INVALID', 'FAILED')),
    outcome_reason TEXT,
    job_id TEXT,
    adoption_job_id TEXT,
    detected_chapter_key TEXT NULL,
    UNIQUE (session_id, position),
    UNIQUE (session_id, path)
);

CREATE TABLE chapter_import_settings (
    id INTEGER PRIMARY KEY CHECK (id = 1),
    max_file_bytes INTEGER NOT NULL CHECK (max_file_bytes > 0),
    max_session_bytes INTEGER NOT NULL CHECK (max_session_bytes >= max_file_bytes),
    max_files INTEGER NOT NULL CHECK (max_files > 0)
);

CREATE TABLE repository_refresh_settings (
    id INTEGER PRIMARY KEY CHECK (id = 1),
    interval_hours INTEGER CHECK (interval_hours IS NULL OR interval_hours IN (6, 12, 24, 48, 72, 168)),
    last_scheduled_at INTEGER,
    last_origin TEXT CHECK (last_origin IS NULL OR last_origin IN ('SCHEDULED', 'MANUAL')),
    last_started_at INTEGER,
    last_finished_at INTEGER,
    last_refreshed INTEGER CHECK (last_refreshed IS NULL OR last_refreshed >= 0),
    last_failed INTEGER CHECK (last_failed IS NULL OR last_failed >= 0),
    last_updates_available INTEGER CHECK (last_updates_available IS NULL OR last_updates_available >= 0),
    CHECK ((last_origin IS NULL AND last_started_at IS NULL AND last_finished_at IS NULL AND last_refreshed IS NULL AND last_failed IS NULL AND last_updates_available IS NULL) OR (last_origin IS NOT NULL AND last_started_at IS NOT NULL AND last_finished_at IS NOT NULL AND last_refreshed IS NOT NULL AND last_failed IS NOT NULL AND last_updates_available IS NOT NULL))
);

CREATE TABLE user_library_entries (
    id INTEGER PRIMARY KEY CHECK (id BETWEEN 1 AND 2147483647),
    user_id INTEGER NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    library_id TEXT NOT NULL REFERENCES server_library_entries (library_id) ON DELETE CASCADE,
    UNIQUE (user_id, library_id)
);
CREATE INDEX user_library_entries_work ON user_library_entries (library_id, user_id);

CREATE TABLE user_categories (
    id INTEGER PRIMARY KEY CHECK (id BETWEEN 1 AND 2147483647),
    user_id INTEGER NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    category_id TEXT NOT NULL UNIQUE,
    name TEXT NOT NULL CHECK (length(name) BETWEEN 1 AND 64),
    name_key TEXT NOT NULL,
    UNIQUE (user_id, category_id),
    UNIQUE (user_id, name_key)
);

CREATE TABLE user_library_entry_categories (
    id INTEGER PRIMARY KEY CHECK (id BETWEEN 1 AND 2147483647),
    user_id INTEGER NOT NULL,
    library_id TEXT NOT NULL,
    category_id TEXT NOT NULL,
    UNIQUE (user_id, library_id, category_id),
    FOREIGN KEY (user_id, library_id) REFERENCES user_library_entries (user_id, library_id) ON DELETE CASCADE,
    FOREIGN KEY (user_id, category_id) REFERENCES user_categories (user_id, category_id) ON DELETE CASCADE
);
CREATE INDEX user_library_entry_categories_category ON user_library_entry_categories (user_id, category_id);

CREATE TABLE user_library_preferences (
    id INTEGER PRIMARY KEY CHECK (id BETWEEN 1 AND 2147483647),
    user_id INTEGER NOT NULL UNIQUE REFERENCES users (id) ON DELETE CASCADE,
    auto_add INTEGER NOT NULL DEFAULT 0 CHECK (auto_add IN (0, 1))
);

CREATE TABLE domain_events (
    id INTEGER PRIMARY KEY CHECK (id BETWEEN 1 AND 2147483647),
    event_id TEXT NOT NULL UNIQUE,
    kind TEXT NOT NULL CHECK (kind IN ('chapters.discovered', 'download.started', 'download.finished', 'new_chapter.downloaded', 'intervention.required', 'download.completed_in_my_library')),
    subject_key TEXT NOT NULL,
    library_id TEXT,
    payload_json TEXT NOT NULL,
    created_at INTEGER NOT NULL,
    dispatched INTEGER NOT NULL DEFAULT 0 CHECK (dispatched IN (0, 1)),
    UNIQUE (kind, subject_key)
);
CREATE INDEX domain_events_pending ON domain_events (dispatched, id);

CREATE TABLE webhook_events (
    id INTEGER PRIMARY KEY CHECK (id BETWEEN 1 AND 2147483647),
    webhook_id TEXT NOT NULL REFERENCES webhooks (webhook_id) ON DELETE CASCADE,
    kind TEXT NOT NULL CHECK (kind IN ('chapters.discovered', 'download.started', 'download.finished', 'new_chapter.downloaded', 'intervention.required', 'download.completed_in_my_library')),
    UNIQUE (webhook_id, kind)
);

INSERT INTO settings (id, max_sources, max_pages, split_target, save_cbz, split_tall) VALUES (1, 2, 4, 4096, 1, 1);
INSERT INTO catalog_cache_settings (id, search_ttl_minutes, details_ttl_minutes) VALUES (1, 30, 30);
INSERT INTO business_writer (id) VALUES (1);
INSERT INTO challenge_solver_settings (id, max_concurrent) VALUES (1, 1);
INSERT INTO chapter_check_settings (id, interval_hours, last_scheduled_at) VALUES (1, 24, NULL);
INSERT INTO library_automation_settings (id, download_new, skip_duplicates, remove_after_marked_read, remove_after_reading, remove_offset, tracker_may_remove, remove_unavailable, removal_disabled_reason) VALUES (1, 1, 1, 0, 'DISABLED', 0, 0, 0, NULL);
INSERT INTO chapter_import_settings (id, max_file_bytes, max_session_bytes, max_files) VALUES (1, 2147483648, 21474836480, 20000);
INSERT INTO repository_refresh_settings (id, interval_hours, last_scheduled_at, last_origin, last_started_at, last_finished_at, last_refreshed, last_failed, last_updates_available) VALUES (1, 24, NULL, NULL, NULL, NULL, NULL, NULL, NULL);
