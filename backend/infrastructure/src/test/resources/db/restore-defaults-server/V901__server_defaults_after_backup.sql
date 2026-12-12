-- After the backup: "Semanais" was recreated as "SEMANAIS" under another id, and "Pausado" exists only here;
-- both are default server categories.
DELETE FROM server_categories WHERE category_id = 'cat-1';
INSERT INTO server_categories (category_id, name, name_key, created_at) VALUES
    ('cat-9', 'SEMANAIS', 'semanais', 2),
    ('cat-2', 'Pausado', 'pausado', 2);
INSERT INTO server_default_categories (category_id) VALUES ('cat-9'), ('cat-2');
