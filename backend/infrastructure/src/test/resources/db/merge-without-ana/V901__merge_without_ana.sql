-- A backup without the restorer "ana" (and, through the cascade, without her data).
DELETE FROM users WHERE public_id = '00000000-0000-4000-8000-000000000001';
