-- A later schema version without structural changes: backups made with it are newer than the plain server.
UPDATE settings SET max_sources = max_sources WHERE id = 1;
