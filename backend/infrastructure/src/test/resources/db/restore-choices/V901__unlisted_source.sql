-- A source installed after the backup, so the file does not list it.
INSERT INTO source_installations (source_id, revision, origin_kind, package_json, version, hash, installed_at, status)
VALUES ('pt.extra', 'rev-3', 'LOCAL_FILE', '{}', '1.0.0', 'sha256-extra', 1, 'READY');
