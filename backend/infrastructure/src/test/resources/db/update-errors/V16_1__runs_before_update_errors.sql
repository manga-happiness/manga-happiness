-- Runs recorded before V17: one of the library, with a failed work, and one of a single work.
INSERT INTO chapter_check_runs (run_id, origin, library_id, state, started_at, finished_at) VALUES
    ('library-run', 'SCHEDULED', NULL, 'COMPLETED', 1, 2),
    ('work-run', 'MANUAL', 'lib-a', 'COMPLETED', 3, 4);
INSERT INTO chapter_check_items (run_id, library_id, title, source_id, outcome, reason, checked_at) VALUES
    ('library-run', 'lib-a', 'Obra A', 'source', 'FAILED', 'HTTP_ERROR', 2);
