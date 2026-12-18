-- The NSFW UI scenario: the controlled installation of `ui-smoke` declares `nsfw: true`.
UPDATE source_installations
SET nsfw = 1, package_json = json_set(package_json, '$.value.nsfw', json('true'))
WHERE source_id = 'test.kotlin';

-- A regular library work of an uninstalled source, so review screens list one NSFW and one regular work.
INSERT INTO server_library_entries (id, library_id, source_id, manga_id, binding_revision, source_revision, added_at, membership_revision, snapshot_json, obtained_at, nsfw)
VALUES (900, 'mh-regular', 'pt.regular', 'regular-work', 1, 'r', 1, 'membership-regular',
  '{"manga":{"reference":{"sourceId":"pt.regular","id":"regular-work","json":"{}","url":null},"title":"Wire regular","coverUrl":null,"description":null,"genres":[],"status":null},"chapters":[{"reference":{"sourceId":"pt.regular","id":"regular-1","json":"{}","url":null},"mangaId":"regular-work","name":"Capítulo 1","number":"1","uploadedAt":null}],"sourceRevision":"r"}',
  1, 0);
INSERT INTO server_library_aliases (id, source_id, manga_id, library_id) VALUES (900, 'pt.regular', 'regular-work', 'mh-regular');

-- The title and cover columns the catalog reads, as every snapshot write fills them.
UPDATE server_library_entries
SET
    title = CASE WHEN json_valid(snapshot_json) THEN COALESCE(json_extract(snapshot_json, '$.manga.title'), '') ELSE '' END,
    source_cover = CASE WHEN json_valid(snapshot_json) AND json_type(snapshot_json, '$.manga.coverUrl') = 'text' AND trim(json_extract(snapshot_json, '$.manga.coverUrl'), ' ') <> '' THEN 1 ELSE 0 END;
