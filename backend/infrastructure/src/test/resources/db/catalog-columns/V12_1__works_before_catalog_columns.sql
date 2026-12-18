-- Works stored before V13 added the catalog columns: their snapshots alone hold the title and the cover.
INSERT INTO server_library_entries (library_id, source_id, manga_id, binding_revision, added_at, membership_revision, snapshot_json, obtained_at) VALUES
    ('lib-covered', 'pt.toonlivre', 'm-covered', 1, 1, 'r1', '{"manga":{"title":"Veletric","coverUrl":"https://example.test/c.png"},"chapters":[],"sourceRevision":"a"}', 1),
    ('lib-blank', 'pt.toonlivre', 'm-blank', 1, 1, 'r1', '{"manga":{"title":"Ágape","coverUrl":"  "},"chapters":[],"sourceRevision":"a"}', 1),
    ('lib-detached', NULL, NULL, 1, 1, 'r1', '{"manga":{"title":"Solo","coverUrl":null},"chapters":[],"sourceRevision":"a"}', 1);
