CREATE TABLE reader_preferences_new (
    id INTEGER PRIMARY KEY CHECK (id BETWEEN 1 AND 2147483647),
    user_id INTEGER NOT NULL UNIQUE REFERENCES users (id) ON DELETE CASCADE,
    mode TEXT NOT NULL CHECK (mode IN ('automatic', 'vertical', 'paged')),
    direction TEXT NOT NULL CHECK (direction IN ('ltr', 'rtl')),
    double_page INTEGER NOT NULL CHECK (double_page IN (0, 1)),
    double_page_start INTEGER NOT NULL CHECK (double_page_start BETWEEN 1 AND 100000),
    fit TEXT NOT NULL CHECK (fit IN ('width', 'screen')),
    updated_at INTEGER NOT NULL
);

INSERT INTO reader_preferences_new (id, user_id, mode, direction, double_page, double_page_start, fit, updated_at)
SELECT id, user_id, mode, direction, double_page, double_page_start, fit, updated_at FROM reader_preferences;

DROP TABLE reader_preferences;
ALTER TABLE reader_preferences_new RENAME TO reader_preferences;

CREATE TABLE reader_work_preferences_new (
    id INTEGER PRIMARY KEY CHECK (id BETWEEN 1 AND 2147483647),
    user_id INTEGER NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    library_id TEXT REFERENCES server_library_entries (library_id) ON DELETE CASCADE,
    source_id TEXT,
    manga_id TEXT,
    mode TEXT NOT NULL CHECK (mode IN ('automatic', 'vertical', 'paged')),
    direction TEXT NOT NULL CHECK (direction IN ('ltr', 'rtl')),
    double_page INTEGER NOT NULL CHECK (double_page IN (0, 1)),
    double_page_start INTEGER NOT NULL CHECK (double_page_start BETWEEN 1 AND 100000),
    fit TEXT NOT NULL CHECK (fit IN ('width', 'screen')),
    updated_at INTEGER NOT NULL,
    CHECK ((library_id IS NOT NULL AND source_id IS NULL AND manga_id IS NULL) OR (library_id IS NULL AND source_id IS NOT NULL AND manga_id IS NOT NULL AND length(source_id) > 0 AND length(manga_id) > 0))
);

INSERT INTO reader_work_preferences_new (id, user_id, library_id, source_id, manga_id, mode, direction, double_page, double_page_start, fit, updated_at)
SELECT id, user_id, library_id, source_id, manga_id, mode, direction, double_page, double_page_start, fit, updated_at FROM reader_work_preferences;

DROP TABLE reader_work_preferences;
ALTER TABLE reader_work_preferences_new RENAME TO reader_work_preferences;

CREATE UNIQUE INDEX reader_work_preferences_library ON reader_work_preferences (user_id, library_id) WHERE library_id IS NOT NULL;

CREATE UNIQUE INDEX reader_work_preferences_source ON reader_work_preferences (user_id, source_id, manga_id) WHERE library_id IS NULL;

CREATE INDEX reader_work_preferences_entry ON reader_work_preferences (library_id);
