-- Release dates of library chapters and the predicted release date of library works. Both are
-- calendar days (YYYY-MM-DD); the server fills the dates of existing chapters and works at startup
-- from the stored data, without querying any source.
ALTER TABLE server_library_chapters ADD COLUMN release_date TEXT NULL CHECK (release_date IS NULL OR length(release_date) = 10);

ALTER TABLE server_library_entries ADD COLUMN predicted_release_date TEXT NULL CHECK (predicted_release_date IS NULL OR length(predicted_release_date) = 10);

ALTER TABLE server_library_entries DROP COLUMN next_check_at;

-- Automatic updates run on a cron expression. A previous interval becomes the matching expression;
-- an installation that never had a library or a run starts with the default of every 12 hours.
CREATE TABLE chapter_check_settings_new (
    id INTEGER PRIMARY KEY CHECK (id = 1),
    automatic_enabled INTEGER NOT NULL CHECK (automatic_enabled IN (0, 1)),
    cron_expression TEXT NOT NULL CHECK (length(cron_expression) BETWEEN 9 AND 256),
    skip_unread INTEGER NOT NULL CHECK (skip_unread IN (0, 1)),
    skip_not_started INTEGER NOT NULL CHECK (skip_not_started IN (0, 1)),
    skip_completed INTEGER NOT NULL CHECK (skip_completed IN (0, 1)),
    skip_cancelled INTEGER NOT NULL CHECK (skip_cancelled IN (0, 1)),
    skip_hiatus INTEGER NOT NULL CHECK (skip_hiatus IN (0, 1)),
    last_fire_slot INTEGER,
    fire_pending INTEGER NOT NULL CHECK (fire_pending IN (0, 1))
);

INSERT INTO chapter_check_settings_new (
    id, automatic_enabled, cron_expression, skip_unread, skip_not_started, skip_completed, skip_cancelled, skip_hiatus,
    last_fire_slot, fire_pending
)
SELECT
    id,
    CASE WHEN interval_hours IS NULL THEN 0 ELSE 1 END,
    CASE
        WHEN NOT EXISTS (SELECT 1 FROM chapter_check_runs) AND NOT EXISTS (SELECT 1 FROM server_library_entries) THEN '0 */12 * * *'
        WHEN interval_hours = 12 THEN '0 */12 * * *'
        WHEN interval_hours = 24 THEN '0 0 * * *'
        WHEN interval_hours = 48 THEN '0 0 */2 * *'
        WHEN interval_hours = 72 THEN '0 0 */3 * *'
        WHEN interval_hours = 168 THEN '0 0 * * 1'
        ELSE '0 */12 * * *'
    END,
    1, 1, 1, 1, 1,
    last_scheduled_at,
    0
FROM chapter_check_settings;

DROP TABLE chapter_check_settings;
ALTER TABLE chapter_check_settings_new RENAME TO chapter_check_settings;

-- A library run plans its works as PENDING items when it starts, so a restart can resume it.
CREATE TABLE chapter_check_items_new (
    id INTEGER PRIMARY KEY CHECK (id BETWEEN 1 AND 2147483647),
    run_id TEXT NOT NULL REFERENCES chapter_check_runs (run_id) ON DELETE CASCADE,
    library_id TEXT NOT NULL,
    title TEXT NOT NULL,
    source_id TEXT NOT NULL,
    outcome TEXT NOT NULL CHECK (outcome IN ('PENDING', 'CHECKED', 'SKIPPED', 'FAILED')),
    reason TEXT,
    discovered INTEGER NOT NULL DEFAULT 0,
    checked_at INTEGER NOT NULL
);

INSERT INTO chapter_check_items_new (id, run_id, library_id, title, source_id, outcome, reason, discovered, checked_at)
SELECT id, run_id, library_id, title, source_id, outcome, reason, discovered, checked_at FROM chapter_check_items;

DROP TABLE chapter_check_items;
ALTER TABLE chapter_check_items_new RENAME TO chapter_check_items;

CREATE INDEX chapter_check_items_run ON chapter_check_items (run_id, outcome);
