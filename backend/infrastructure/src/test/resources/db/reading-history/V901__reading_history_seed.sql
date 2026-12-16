-- Two readers with progress on works in and out of their personal libraries, and the history it left.
INSERT INTO server_library_entries (id, library_id, source_id, manga_id, binding_revision, source_revision, added_at, membership_revision, snapshot_json, obtained_at, chapters_obtained_at, check_mode, check_fixed_days, check_interval_days, predicted_release_date, removal_pending, nsfw) VALUES (1, 'personal', 'source', 'm-personal', 1, NULL, 1, 'r1', '{}', 1, NULL, 'AUTO', NULL, NULL, NULL, 0, NULL);
INSERT INTO server_library_entries (id, library_id, source_id, manga_id, binding_revision, source_revision, added_at, membership_revision, snapshot_json, obtained_at, chapters_obtained_at, check_mode, check_fixed_days, check_interval_days, predicted_release_date, removal_pending, nsfw) VALUES (2, 'outside', 'source', 'm-outside', 1, NULL, 1, 'r1', '{}', 1, NULL, 'AUTO', NULL, NULL, NULL, 0, NULL);
INSERT INTO server_library_entries (id, library_id, source_id, manga_id, binding_revision, source_revision, added_at, membership_revision, snapshot_json, obtained_at, chapters_obtained_at, check_mode, check_fixed_days, check_interval_days, predicted_release_date, removal_pending, nsfw) VALUES (3, 'detached', NULL, NULL, 1, NULL, 1, 'r1', '{}', 1, NULL, 'AUTO', NULL, NULL, NULL, 0, NULL);
INSERT INTO server_library_entries (id, library_id, source_id, manga_id, binding_revision, source_revision, added_at, membership_revision, snapshot_json, obtained_at, chapters_obtained_at, check_mode, check_fixed_days, check_interval_days, predicted_release_date, removal_pending, nsfw) VALUES (4, 'unread', 'source', 'm-unread', 1, NULL, 1, 'r1', '{}', 1, NULL, 'AUTO', NULL, NULL, NULL, 0, NULL);

INSERT INTO users (id, public_id, username, password_hash, role, disabled, language, created_at, updated_at, password_changed_at, hide_nsfw, hide_nsfw_opds) VALUES (1, '00000000-0000-0000-0000-000000000001', 'Ana', 'fixture', 'reader', 0, 'auto', 1, 1, 1, 1, 1);
INSERT INTO users (id, public_id, username, password_hash, role, disabled, language, created_at, updated_at, password_changed_at, hide_nsfw, hide_nsfw_opds) VALUES (2, '00000000-0000-0000-0000-000000000002', 'Bia', 'fixture', 'reader', 0, 'auto', 1, 1, 1, 1, 1);

INSERT INTO chapter_progress (id, user_id, source_id, manga_id, chapter_id, state, source_page, part, image_index, revision, updated_at, chapter_key) VALUES (1, 1, 'source', 'm-personal', 'older', 'read', NULL, NULL, NULL, 1, 100, NULL);
INSERT INTO chapter_progress (id, user_id, source_id, manga_id, chapter_id, state, source_page, part, image_index, revision, updated_at, chapter_key) VALUES (2, 1, 'source', 'm-personal', 'latest', 'reading', 4, 1, 4, 1, 200, NULL);
INSERT INTO chapter_progress (id, user_id, source_id, manga_id, chapter_id, state, source_page, part, image_index, revision, updated_at, chapter_key) VALUES (3, 1, 'source', 'm-personal', 'unread', 'unread', NULL, NULL, NULL, 1, 300, NULL);
INSERT INTO chapter_progress (id, user_id, source_id, manga_id, chapter_id, state, source_page, part, image_index, revision, updated_at, chapter_key) VALUES (4, 1, 'source', 'm-outside', 'outside', 'read', NULL, NULL, NULL, 1, 400, NULL);
INSERT INTO chapter_progress (id, user_id, source_id, manga_id, chapter_id, state, source_page, part, image_index, revision, updated_at, chapter_key) VALUES (5, 1, 'source', 'm-detached', 'old-binding', 'read', NULL, NULL, NULL, 1, 500, NULL);
INSERT INTO chapter_progress (id, user_id, source_id, manga_id, chapter_id, state, source_page, part, image_index, revision, updated_at, chapter_key) VALUES (6, 1, 'source', 'm-unread', 'unread', 'unread', NULL, NULL, NULL, 1, 600, NULL);
INSERT INTO chapter_progress (id, user_id, source_id, manga_id, chapter_id, state, source_page, part, image_index, revision, updated_at, chapter_key) VALUES (7, 2, 'source', 'm-personal', 'other-account', 'read', NULL, NULL, NULL, 1, 700, NULL);

INSERT INTO user_library_entries (id, user_id, library_id) VALUES (1, 1, 'personal');
INSERT INTO user_library_entries (id, user_id, library_id) VALUES (2, 1, 'detached');
INSERT INTO user_library_entries (id, user_id, library_id) VALUES (3, 1, 'unread');
INSERT INTO user_library_entries (id, user_id, library_id) VALUES (4, 2, 'personal');

INSERT INTO reading_history (id, user_id, library_id, source_id, manga_id, chapter_id, chapter_name, chapter_number, read_at) VALUES (1, 1, 'personal', 'source', 'm-personal', 'latest', NULL, NULL, 200);
INSERT INTO reading_history (id, user_id, library_id, source_id, manga_id, chapter_id, chapter_name, chapter_number, read_at) VALUES (2, 2, 'personal', 'source', 'm-personal', 'other-account', NULL, NULL, 700);
