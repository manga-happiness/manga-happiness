-- A migration newer than the backup: it gives existing runner settings three workers, as a later
-- version could, so a restored backup of the previous schema must come out with that value.
UPDATE runner_settings SET workers = 3 WHERE id = 1;
