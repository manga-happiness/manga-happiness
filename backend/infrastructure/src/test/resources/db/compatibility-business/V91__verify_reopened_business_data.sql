CREATE TEMP TABLE reopened_business_checks (valid INTEGER NOT NULL CHECK (valid = 1));

INSERT INTO reopened_business_checks
SELECT count(*) = 1 AND min(language) = 'pt-br' AND min(username) = 'Ana' FROM users
UNION ALL
SELECT count(*) = 1 FROM user_sessions
UNION ALL
SELECT count(*) = 1 AND min(mode) = 'vertical' AND min(double_page_start) = 2 FROM reader_preferences
UNION ALL
SELECT count(*) = 1 AND min(source_id) = 'fixture' AND min(direction) = 'ltr' FROM reader_work_preferences
UNION ALL
SELECT count(*) = 1 AND min(state) = 'reading' AND min(source_page) = 3 AND min(part) = 2 FROM chapter_progress
UNION ALL
SELECT NOT EXISTS (SELECT 1 FROM users WHERE lower(username) = 'ana' AND username <> 'Ana')
UNION ALL
SELECT count(*) = 1 AND min(save_cbz) = 0 AND min(split_tall) = 0 FROM settings
UNION ALL
SELECT count(*) = 1 AND min(values_json) = '{"enabled":false}' FROM source_preferences
UNION ALL
SELECT count(*) = 1 AND min(id) = 1 AND min(kind) = 'fixture' FROM queue_events;

DROP TABLE reopened_business_checks;
