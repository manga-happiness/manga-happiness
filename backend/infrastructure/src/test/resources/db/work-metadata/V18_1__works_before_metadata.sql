-- Works stored before V19: a title kept by a migration replaced the source's inside the snapshot, and
-- a stored cover did not say who chose it.
INSERT INTO server_library_entries
    (library_id, source_id, manga_id, binding_revision, added_at, membership_revision, snapshot_json, obtained_at, title, source_cover, kept_title)
VALUES
    ('lib-kept', 'source', 'm-kept', 2, 1, 'r1', '{"manga":{"reference":{"sourceId":"source","id":"m-kept","json":"{}","url":null},"title":"Kept name","coverUrl":"https://example.test/c.png","description":"From the source","genres":[],"status":null,"completed":false},"chapters":[],"sourceRevision":"fixture-a"}', 1, 'Kept name', 1, 'Kept name'),
    ('lib-plain', 'source', 'm-plain', 1, 1, 'r2', '{"manga":{"reference":{"sourceId":"source","id":"m-plain","json":"{}","url":null},"title":"Plain","coverUrl":null,"description":null,"genres":[],"status":null,"completed":false},"chapters":[],"sourceRevision":"fixture-a"}', 1, 'Plain', 0, NULL);

INSERT INTO server_library_covers (library_id, sha256, content_type, bytes, source_cover_url, stored_at)
VALUES ('lib-kept', 'aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa', 'image/png', 3, 'https://example.test/c.png', 1);
