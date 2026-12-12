-- After the backup: other server and personal defaults, which a file with the default groups replaces.
DELETE FROM server_default_categories;
INSERT INTO server_categories (category_id, name, name_key, created_at) VALUES ('cat-3', 'Lendo', 'lendo', 2);
INSERT INTO server_default_categories (category_id) VALUES ('cat-3');
DELETE FROM user_default_categories WHERE user_id = 1;
