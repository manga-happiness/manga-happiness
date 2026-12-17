-- The periodic synchronization of every linked work of the personal library, per tracker connection:
-- its period in hours (0 when off) and when its last run started.
ALTER TABLE tracker_connections ADD COLUMN library_sync_hours INTEGER NOT NULL DEFAULT 0 CHECK (library_sync_hours IN (0, 12, 24));
ALTER TABLE tracker_connections ADD COLUMN library_synced_at INTEGER NULL;
