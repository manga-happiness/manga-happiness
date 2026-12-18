-- A backup whose library lost "lib-b" and gained "lib-c".
DELETE FROM server_library_entries WHERE library_id = 'lib-b';
INSERT INTO server_library_entries (library_id, source_id, manga_id, binding_revision, added_at, membership_revision, snapshot_json, obtained_at)
VALUES ('lib-c', 'pt.toonlivre', 'm-c', 1, 1, 'r1', '{}', 1);

-- The title and cover columns the catalog reads, as every snapshot write fills them.
UPDATE server_library_entries
SET
    title = CASE WHEN json_valid(snapshot_json) THEN COALESCE(json_extract(snapshot_json, '$.manga.title'), '') ELSE '' END,
    source_cover = CASE WHEN json_valid(snapshot_json) AND json_type(snapshot_json, '$.manga.coverUrl') = 'text' AND trim(json_extract(snapshot_json, '$.manga.coverUrl'), ' ') <> '' THEN 1 ELSE 0 END;
