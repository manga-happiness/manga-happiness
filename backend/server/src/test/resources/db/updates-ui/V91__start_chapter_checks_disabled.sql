-- The updates UI test enables the scheduled check after both readers have opened their screens.
UPDATE chapter_check_settings SET automatic_enabled = 0 WHERE id = 1;
-- The test admits one download itself after verifying its initial state.
UPDATE library_automation_settings SET download_new = 0 WHERE id = 1;
