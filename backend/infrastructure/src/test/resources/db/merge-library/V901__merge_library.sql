-- A backup whose library lost "lib-b" and gained "lib-c".
DELETE FROM server_library_entries WHERE library_id = 'lib-b';
INSERT INTO server_library_entries (library_id, source_id, manga_id, binding_revision, added_at, membership_revision, snapshot_json, obtained_at)
VALUES ('lib-c', 'pt.toonlivre', 'm-c', 1, 1, 'r1', '{}', 1);
