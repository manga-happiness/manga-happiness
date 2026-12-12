-- A backup where "ana" has another numeric id (as on another server) and unread progress.
UPDATE users SET id = 9 WHERE public_id = '00000000-0000-4000-8000-000000000001';
UPDATE chapter_progress SET user_id = 9, state = 'unread' WHERE user_id = 1;
UPDATE reader_work_preferences SET user_id = 9 WHERE user_id = 1;
