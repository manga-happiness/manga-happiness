INSERT INTO server_library_entries (library_id, binding_revision, added_at, membership_revision, snapshot_json, obtained_at)
VALUES
    ('fixture-a', 1, 1, 'a', '{"manga":{"reference":{"sourceId":"fixture","id":"a","json":"{}"},"title":"Atlas"},"chapters":[]}', 1),
    ('fixture-b', 1, 2, 'b', '{"manga":{"reference":{"sourceId":"fixture","id":"b","json":"{}"},"title":"Atlas II"},"chapters":[]}', 1),
    ('fixture-c', 1, 3, 'c', '{"manga":{"reference":{"sourceId":"fixture","id":"c","json":"{}"},"title":"Contraponto"},"chapters":[]}', 1);
INSERT INTO server_categories (category_id, name, name_key, created_at)
VALUES ('weekly', 'Semanal', 'semanal', 1);
INSERT INTO server_library_entry_categories (library_id, category_id)
VALUES ('fixture-a', 'weekly'), ('fixture-c', 'weekly');

-- The title and cover columns the catalog reads, as every snapshot write fills them.
UPDATE server_library_entries
SET
    title = CASE WHEN json_valid(snapshot_json) THEN COALESCE(json_extract(snapshot_json, '$.manga.title'), '') ELSE '' END,
    source_cover = CASE WHEN json_valid(snapshot_json) AND json_type(snapshot_json, '$.manga.coverUrl') = 'text' AND trim(json_extract(snapshot_json, '$.manga.coverUrl'), ' ') <> '' THEN 1 ELSE 0 END;
