-- What a run covers. Runs recorded before kept only the work of a run of one work.
ALTER TABLE chapter_check_runs ADD COLUMN scope TEXT NOT NULL DEFAULT 'LIBRARY' CHECK (scope IN ('LIBRARY', 'WORK', 'RETRY'));

UPDATE chapter_check_runs SET scope = 'WORK' WHERE library_id IS NOT NULL;

-- The status of an HTTP failure, and the verification a skipped work still waits for.
ALTER TABLE chapter_check_items ADD COLUMN http_status INTEGER NULL CHECK (http_status IS NULL OR http_status BETWEEN 100 AND 599);
ALTER TABLE chapter_check_items ADD COLUMN waiting_intervention_id TEXT NULL;

CREATE INDEX chapter_check_items_waiting ON chapter_check_items (waiting_intervention_id) WHERE waiting_intervention_id IS NOT NULL;

-- Library works whose latest chapter check failed and that were not updated since, one row per work.
-- A row without a code only waits for its verification to end and is not an error yet.
CREATE TABLE library_update_errors (
    id INTEGER PRIMARY KEY CHECK (id BETWEEN 1 AND 2147483647),
    library_id TEXT NOT NULL UNIQUE REFERENCES server_library_entries (library_id) ON DELETE CASCADE,
    code TEXT,
    http_status INTEGER CHECK (http_status IS NULL OR http_status BETWEEN 100 AND 599),
    failed_at INTEGER,
    waiting_intervention_id TEXT,
    CHECK (code IS NOT NULL OR waiting_intervention_id IS NOT NULL),
    CHECK ((code IS NULL) = (failed_at IS NULL)),
    CHECK (http_status IS NULL OR code IS NOT NULL)
);

CREATE INDEX library_update_errors_waiting ON library_update_errors (waiting_intervention_id) WHERE waiting_intervention_id IS NOT NULL;
