-- The server queue of chapter imports: a confirmed session waits as QUEUED at its queue position,
-- is applied as APPLYING (a new attempt each time the queue takes it), is skipped while PAUSED and
-- ends in the history as DONE or CANCELLED, with the time it finished. Items left by a cancellation
-- end as CANCELLED. SQLite cannot change a CHECK constraint, so both tables are rebuilt: the items
-- are copied first, because dropping the sessions would cascade to them.
CREATE TABLE chapter_import_sessions_new (
    id INTEGER PRIMARY KEY CHECK (id BETWEEN 1 AND 2147483647),
    public_id TEXT NOT NULL UNIQUE CHECK (length(public_id) = 36),
    owner_id TEXT NOT NULL REFERENCES users (public_id) ON DELETE CASCADE,
    state TEXT NOT NULL CHECK (
        state IN ('UPLOADING', 'ANALYZING', 'REVIEW', 'QUEUED', 'APPLYING', 'PAUSED', 'DONE', 'CANCELLED', 'DISCARDED')
    ),
    replace_existing INTEGER NOT NULL DEFAULT 0 CHECK (replace_existing IN (0, 1)),
    uploaded_files INTEGER NOT NULL DEFAULT 0 CHECK (uploaded_files >= 0),
    uploaded_bytes INTEGER NOT NULL DEFAULT 0 CHECK (uploaded_bytes >= 0),
    revision INTEGER NOT NULL DEFAULT 1 CHECK (revision >= 1),
    created_at INTEGER NOT NULL,
    updated_at INTEGER NOT NULL,
    expires_at INTEGER NOT NULL,
    queue_position INTEGER NULL CHECK (queue_position IS NULL OR queue_position >= 0),
    queued_at INTEGER NULL,
    finished_at INTEGER NULL,
    attempt INTEGER NOT NULL DEFAULT 0 CHECK (attempt >= 0)
);

-- A confirmation a previous version was applying enters the queue in the order it last changed;
-- a reported one enters the history at its last change.
INSERT INTO chapter_import_sessions_new (
    id, public_id, owner_id, state, replace_existing, uploaded_files, uploaded_bytes, revision, created_at, updated_at,
    expires_at, queue_position, queued_at, finished_at, attempt
)
SELECT
    id, public_id, owner_id, state, replace_existing, uploaded_files, uploaded_bytes, revision, created_at, updated_at,
    expires_at,
    CASE WHEN state = 'APPLYING' THEN (
        SELECT count(*) FROM chapter_import_sessions earlier
        WHERE earlier.state = 'APPLYING'
          AND (earlier.updated_at < chapter_import_sessions.updated_at
               OR (earlier.updated_at = chapter_import_sessions.updated_at AND earlier.id < chapter_import_sessions.id))
    ) END,
    CASE WHEN state = 'APPLYING' THEN updated_at END,
    CASE WHEN state = 'DONE' THEN updated_at END,
    0
FROM chapter_import_sessions;

CREATE TABLE chapter_import_items_new (
    id INTEGER PRIMARY KEY CHECK (id BETWEEN 1 AND 2147483647),
    public_id TEXT NOT NULL UNIQUE,
    session_id TEXT NOT NULL REFERENCES chapter_import_sessions_new (public_id) ON DELETE CASCADE,
    position INTEGER NOT NULL CHECK (position >= 0),
    path TEXT NOT NULL,
    kind TEXT NOT NULL CHECK (kind IN ('ARCHIVE', 'FOLDER')),
    bytes INTEGER NOT NULL CHECK (bytes >= 0),
    image_count INTEGER NOT NULL DEFAULT 0 CHECK (image_count >= 0),
    invalid_reason TEXT,
    detected_source_id TEXT,
    detected_manga_id TEXT,
    detected_chapter_id TEXT,
    detected_number TEXT,
    comic_series TEXT,
    comic_number TEXT,
    folder_title TEXT,
    chapter_name TEXT NOT NULL,
    suggested_library_id TEXT,
    suggestion_layer TEXT CHECK (suggestion_layer IN ('MANIFEST', 'COMIC_INFO', 'MIHON', 'NAME')),
    library_id TEXT,
    chapter_id TEXT,
    assigned_by TEXT CHECK (assigned_by IN ('MANIFEST', 'USER')),
    chapter_chosen INTEGER NOT NULL DEFAULT 0 CHECK (chapter_chosen IN (0, 1)),
    marked INTEGER NOT NULL DEFAULT 0 CHECK (marked IN (0, 1)),
    outcome TEXT CHECK (outcome IN ('IMPORTED', 'SKIPPED', 'INVALID', 'FAILED', 'CANCELLED')),
    outcome_reason TEXT,
    job_id TEXT,
    adoption_job_id TEXT,
    detected_chapter_key TEXT NULL,
    local_chapter INTEGER NOT NULL DEFAULT 0 CHECK (local_chapter IN (0, 1)),
    local_number TEXT NULL CHECK (local_number IS NULL OR length(local_number) BETWEEN 1 AND 32),
    local_name TEXT NULL CHECK (local_name IS NULL OR length(local_name) BETWEEN 1 AND 512),
    comic_title TEXT NULL CHECK (comic_title IS NULL OR length(comic_title) <= 512),
    UNIQUE (session_id, position),
    UNIQUE (session_id, path)
);

INSERT INTO chapter_import_items_new (
    id, public_id, session_id, position, path, kind, bytes, image_count, invalid_reason, detected_source_id,
    detected_manga_id, detected_chapter_id, detected_number, comic_series, comic_number, folder_title, chapter_name,
    suggested_library_id, suggestion_layer, library_id, chapter_id, assigned_by, chapter_chosen, marked, outcome,
    outcome_reason, job_id, adoption_job_id, detected_chapter_key, local_chapter, local_number, local_name, comic_title
)
SELECT
    id, public_id, session_id, position, path, kind, bytes, image_count, invalid_reason, detected_source_id,
    detected_manga_id, detected_chapter_id, detected_number, comic_series, comic_number, folder_title, chapter_name,
    suggested_library_id, suggestion_layer, library_id, chapter_id, assigned_by, chapter_chosen, marked, outcome,
    outcome_reason, job_id, adoption_job_id, detected_chapter_key, local_chapter, local_number, local_name, comic_title
FROM chapter_import_items;

DROP TABLE chapter_import_items;
DROP TABLE chapter_import_sessions;
ALTER TABLE chapter_import_sessions_new RENAME TO chapter_import_sessions;
ALTER TABLE chapter_import_items_new RENAME TO chapter_import_items;

CREATE INDEX chapter_import_sessions_owner ON chapter_import_sessions (owner_id, state);
-- The review looks for the same chapter in other imports of the queue.
CREATE INDEX chapter_import_items_chapter ON chapter_import_items (library_id, chapter_id);

-- The space every pending import (drafts and the queue) may take together, never below the session limit.
ALTER TABLE chapter_import_settings ADD COLUMN max_pending_bytes INTEGER NOT NULL DEFAULT 107374182400 CHECK (max_pending_bytes > 0);
UPDATE chapter_import_settings SET max_pending_bytes = max(max_pending_bytes, max_session_bytes);
