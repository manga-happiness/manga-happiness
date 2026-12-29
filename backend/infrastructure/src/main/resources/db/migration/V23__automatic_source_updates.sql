-- The scheduled refresh of the repository indexes also updates the installed sources, unless an administrator turns
-- that off: whether a source it found still waits for its downloads to end, and how many updates the latest run started.
ALTER TABLE repository_refresh_settings ADD COLUMN update_sources INTEGER NOT NULL DEFAULT 1 CHECK (update_sources IN (0, 1));
ALTER TABLE repository_refresh_settings ADD COLUMN updates_pending INTEGER NOT NULL DEFAULT 0 CHECK (updates_pending IN (0, 1));
ALTER TABLE repository_refresh_settings ADD COLUMN last_updates_started INTEGER NOT NULL DEFAULT 0 CHECK (last_updates_started >= 0);
