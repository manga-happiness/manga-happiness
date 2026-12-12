-- A backup without "bia", with "ana" changed and a new account "caio".
DELETE FROM users WHERE public_id = '00000000-0000-4000-8000-000000000002';
UPDATE users SET language = 'en-us' WHERE public_id = '00000000-0000-4000-8000-000000000001';
INSERT INTO users (id, public_id, username, password_hash, role, disabled, language, created_at, updated_at, password_changed_at)
SELECT 7, '00000000-0000-4000-8000-000000000003', 'caio', password_hash, 'reader', 0, 'auto', 1, 1, 1 FROM users WHERE id = 1;
