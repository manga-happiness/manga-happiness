-- The title a migration kept from the previous source: every later snapshot of the work keeps it instead of the source's.
ALTER TABLE server_library_entries ADD COLUMN kept_title TEXT NULL CHECK (kept_title IS NULL OR length(kept_title) <= 4096);
