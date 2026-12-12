-- Simulates the removal of every source: library entries become detached and keep their covers.
UPDATE server_library_entries
SET source_id = NULL, manga_id = NULL, source_revision = NULL, binding_revision = binding_revision + 1;
