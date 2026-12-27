-- Business data in every backup group, plus sessions, covers and runtime state that backups never keep.
INSERT INTO users (id, public_id, username, password_hash, role, disabled, language, created_at, updated_at, password_changed_at) VALUES
    (1, '00000000-0000-4000-8000-000000000001', 'ana', '$argon2id$v=19$m=19456,t=2,p=1$c2FsdHNhbHQ$aGFzaGhhc2hoYXNoaGFzaGhhc2hoYXNoaGFzaA', 'admin', 0, 'pt-br', 1, 1, 1),
    (2, '00000000-0000-4000-8000-000000000002', 'bia', '$argon2id$v=19$m=19456,t=2,p=1$c2FsdHNhbHQ$aGFzaGhhc2hoYXNoaGFzaGhhc2hoYXNoaGFzaA', 'reader', 0, 'auto', 1, 1, 1);
INSERT INTO user_sessions (id, public_id, token_hash, user_id, created_at, last_used_at, expires_at, absolute_expires_at) VALUES
    (1, 'aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa', 'aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa', 1, 1, 1, 9999999999999, 9999999999999),
    (2, 'bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb', 'bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb', 2, 1, 1, 9999999999999, 9999999999999);

INSERT INTO source_repositories (id, external_id, url, created_at, revision, query_revision, catalog_revision, name) VALUES
    (1, 'repo-1', 'https://repo.example/index.json', 1, 1, 1, 1, 'Exemplo');
INSERT INTO source_offers (id, external_id, repository_id, source_id, catalog_revision, obtained_at, package_json) VALUES
    (1, 'offer-1', 'repo-1', 'pt.toonlivre', 1, 1, '{}');
INSERT INTO source_installations (id, source_id, revision, repository_id, origin_kind, origin_url, package_json, version, hash, installed_at, status) VALUES
    (1, 'pt.toonlivre', 'rev-1', 'repo-1', 'REPOSITORY', 'https://repo.example/toonlivre.zip', '{"files":["toonlivre-package-code.mjs"]}', '1.2.0', 'sha256-toonlivre', 1, 'READY'),
    (2, 'pt.local', 'rev-2', NULL, 'LOCAL_FILE', NULL, '{}', '0.1.0', 'sha256-local', 1, 'READY');
INSERT INTO source_preferences (id, source_id, values_json) VALUES (1, 'pt.toonlivre', '{"quality":"high"}');

INSERT INTO mangas (id, source_id, external_id, reference_json, title, genres_json) VALUES (1, 'pt.toonlivre', 'm-a', '{}', 'Obra A', '[]');
INSERT INTO chapters (id, source_id, manga_id, external_id, reference_json, name, number) VALUES (1, 'pt.toonlivre', 'm-a', 'ch-1', '{}', 'Capítulo 1', '1');
INSERT INTO server_library_entries (id, library_id, source_id, manga_id, binding_revision, added_at, membership_revision, snapshot_json, obtained_at) VALUES
    (1, 'lib-a', 'pt.toonlivre', 'm-a', 1, 1, 'r1', '{"title":"Obra A"}', 1),
    (2, 'lib-b', 'pt.toonlivre', 'm-b', 1, 1, 'r1', '{"title":"Obra B"}', 1);
INSERT INTO server_library_chapters (id, library_id, chapter_id, chapter_json, number_canonical, position, first_seen_at, last_seen_at, available_at_source, chapter_key) VALUES
    (1, 'lib-a', 'ch-1', '{}', '1', 0, 1, 1, 1, '11111111-1111-4111-8111-111111111111');
INSERT INTO server_categories (id, category_id, name, name_key, created_at) VALUES (1, 'cat-1', 'Semanais', 'semanais', 1);
INSERT INTO server_library_entry_categories (id, library_id, category_id) VALUES (1, 'lib-a', 'cat-1');
INSERT INTO server_default_categories (id, category_id) VALUES (1, 'cat-1');
INSERT INTO server_library_covers (id, library_id, sha256, content_type, bytes, stored_at) VALUES
    (1, 'lib-a', 'cccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccc', 'image/jpeg', 10, 1);
-- Thumbnails of a listed chapter, of a chapter the list no longer has and of the other work.
INSERT INTO server_library_chapter_thumbnails (id, library_id, chapter_id, sha256, content_type, bytes, source_thumbnail_url, stored_at) VALUES
    (1, 'lib-a', 'ch-1', 'dddddddddddddddddddddddddddddddddddddddddddddddddddddddddddddddd', 'image/jpeg', 10, 'https://example.test/ch-1.jpg', 1),
    (2, 'lib-a', 'ch-9', 'eeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeeee', 'image/jpeg', 10, 'https://example.test/ch-9.jpg', 1),
    (3, 'lib-b', 'ch-2', 'dddddddddddddddddddddddddddddddddddddddddddddddddddddddddddddddd', 'image/jpeg', 10, 'https://example.test/ch-2.jpg', 1);

INSERT INTO user_library_entries (id, user_id, library_id) VALUES (1, 1, 'lib-a'), (2, 2, 'lib-a'), (3, 2, 'lib-b');
INSERT INTO user_categories (id, user_id, category_id, name, name_key) VALUES (1, 1, 'uc-ana', 'Favoritas', 'favoritas'), (2, 2, 'uc-bia', 'Depois', 'depois');
INSERT INTO user_library_entry_categories (id, user_id, library_id, category_id) VALUES (1, 1, 'lib-a', 'uc-ana'), (2, 2, 'lib-b', 'uc-bia');
INSERT INTO user_library_preferences (id, user_id, auto_add) VALUES (1, 2, 1);
INSERT INTO user_default_categories (id, user_id, category_id) VALUES (1, 1, 'uc-ana'), (2, 2, 'uc-bia');

INSERT INTO chapter_progress (id, user_id, source_id, manga_id, chapter_id, state, revision, updated_at, chapter_key) VALUES
    (1, 1, 'pt.toonlivre', 'm-a', 'ch-1', 'read', 1, 1, '11111111-1111-4111-8111-111111111111');
INSERT INTO reading_history (user_id, library_id, source_id, manga_id, chapter_id, read_at) VALUES
    (1, 'lib-a', 'pt.toonlivre', 'm-a', 'ch-1', 100),
    (2, 'lib-b', 'pt.toonlivre', 'm-b', 'ch-2', 200);
INSERT INTO reader_work_preferences (id, user_id, library_id, mode, direction, double_page, double_page_start, fit, updated_at) VALUES
    (1, 1, 'lib-a', 'paged', 'rtl', 0, 1, 'width', 1);
INSERT INTO pending_removals (id, user_id, source_id, manga_id, chapter_id, created_at, touched_at) VALUES
    (1, '00000000-0000-4000-8000-000000000001', 'pt.toonlivre', 'm-a', 'ch-1', 1, 1);

INSERT INTO webhooks (id, webhook_id, user_id, name, enabled, method, url_template, created_at, updated_at) VALUES
    (1, 'wh-1', '00000000-0000-4000-8000-000000000001', 'Avisos', 1, 'POST', 'https://hooks.example/a', 1, 1);
INSERT INTO webhook_events (id, webhook_id, kind) VALUES (1, 'wh-1', 'download.finished');
INSERT INTO webhook_deliveries (id, delivery_id, webhook_id, kind, context_json, test, state, attempts, next_attempt_at, created_at, updated_at) VALUES
    (1, 'del-1', 'wh-1', 'download.finished', '{}', 0, 'SENT', 1, 1, 1, 1);
INSERT INTO reading_api_keys (id, key_id, user_id, name, secret_hash, created_at) VALUES
    (1, '00000000-0000-4000-8000-0000000000aa', 1, 'Leitor', 'dddddddddddddddddddddddddddddddddddddddddddddddddddddddddddddddd', 1);

INSERT INTO jobs (id, external_id, source_id, manga_id, chapter_id, manga_title, chapter_name, reference_json, save_cbz, split_tall, split_target, status, created_at, updated_at, revision, library_id, chapter_key) VALUES
    (1, 'job-1', 'pt.toonlivre', 'm-a', 'ch-1', 'Obra A', 'Capítulo 1', '{}', 1, 1, 4096, 'COMPLETED', 1, 1, 1, 'lib-a', '11111111-1111-4111-8111-111111111111');
INSERT INTO downloaded_chapters (id, download_id, library_id, chapter_key, source_id, manga_id, chapter_id, chapter_number, manga_title, chapter_name, relative_path, format, file_count, bytes, origin, created_at) VALUES
    (1, 'job-1', 'lib-a', '11111111-1111-4111-8111-111111111111', 'pt.toonlivre', 'm-a', 'ch-1', '1', 'Obra A', 'Capítulo 1', 'library/manga-Obra A-12345678/chapter-Capítulo 1-job-1.cbz', 'CBZ', 1, 10, 'DOWNLOADED', 1);
INSERT INTO output_removals (id, relative_path, download_id, reason, created_at) VALUES
    (1, 'library/manga-Obra A-12345678/chapter-Capítulo 1-job-0.cbz', 'job-0', 'REPLACED', 1);
INSERT INTO download_candidates (id, download_id, library_id, chapter_key, source_id, manga_id, chapter_id, chapter_number, manga_title, chapter_name, output_path, format, file_count, bytes, origin, created_at, admitted_at, sequence) VALUES
    (1, 'job-c', NULL, NULL, 'pt.toonlivre', 'm-c', 'ch-1', '1', 'Obra C', 'Capítulo 1', '/d/library/manga-Obra C-12345678/chapter-Capítulo 1-job-c', 'FOLDER', 1, 0, 'DOWNLOADED', 1, 1, 1);
INSERT INTO pages (id, job_id, external_id, source_index, reference_json, status) VALUES (1, 'job-1', 'p-1', 0, '{}', 'COMPLETED');
INSERT INTO queue_events (kind, job_id, created_at) VALUES ('job', 'job-1', 1);
INSERT INTO runtime_sessions (id, external_id, source_id, generation, revision, status) VALUES (1, 'rs-1', 'pt.toonlivre', 1, 1, 'READY');
INSERT INTO domain_events (id, event_id, kind, subject_key, payload_json, created_at) VALUES (1, 'ev-1', 'download.finished', 'job-1', '{}', 1);
INSERT INTO chapter_import_sessions (id, public_id, owner_id, state, created_at, updated_at, expires_at) VALUES
    (1, '00000000-0000-4000-8000-0000000000bb', '00000000-0000-4000-8000-000000000001', 'REVIEW', 1, 1, 9999999999999);

-- The title and cover columns the catalog reads, as every snapshot write fills them.
UPDATE server_library_entries
SET
    title = CASE WHEN json_valid(snapshot_json) THEN COALESCE(json_extract(snapshot_json, '$.manga.title'), '') ELSE '' END,
    source_cover = CASE WHEN json_valid(snapshot_json) AND json_type(snapshot_json, '$.manga.coverUrl') = 'text' AND trim(json_extract(snapshot_json, '$.manga.coverUrl'), ' ') <> '' THEN 1 ELSE 0 END;
