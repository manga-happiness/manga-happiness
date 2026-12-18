-- The columns library searches read instead of parsing each work's snapshot: the title the snapshot
-- shows (a kept title included) and whether its source names a cover. Every write of the snapshot
-- writes them too; existing works are filled once from their snapshots here.
ALTER TABLE server_library_entries ADD COLUMN title TEXT NOT NULL DEFAULT '';
ALTER TABLE server_library_entries ADD COLUMN source_cover INTEGER NOT NULL DEFAULT 0 CHECK (source_cover IN (0, 1));

UPDATE server_library_entries
SET
    title = CASE WHEN json_valid(snapshot_json) THEN COALESCE(json_extract(snapshot_json, '$.manga.title'), '') ELSE '' END,
    source_cover =
        CASE
            WHEN json_valid(snapshot_json) AND json_type(snapshot_json, '$.manga.coverUrl') = 'text'
                AND trim(json_extract(snapshot_json, '$.manga.coverUrl'), ' ') <> '' THEN 1
            ELSE 0
        END;
