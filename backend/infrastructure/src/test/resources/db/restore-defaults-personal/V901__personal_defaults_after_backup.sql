-- After the backup: ana recreated "Favoritas" as "FAVORITAS" under another id, and bia made "Lixo", which the
-- backup does not have; both are personal defaults, beside bia's "Depois" from the backup.
DELETE FROM user_categories WHERE category_id = 'uc-ana';
INSERT INTO user_categories (user_id, category_id, name, name_key) VALUES
    (1, 'uc-ana-2', 'FAVORITAS', 'favoritas'),
    (2, 'uc-lixo', 'Lixo', 'lixo');
INSERT INTO user_default_categories (user_id, category_id) VALUES (1, 'uc-ana-2'), (2, 'uc-lixo');
