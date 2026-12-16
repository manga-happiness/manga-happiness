-- Local chapters: chapters a chapter import created in a library work because its source lists no
-- chapter for them. They are never available at the source and are read only through their
-- imported download.
ALTER TABLE server_library_chapters ADD COLUMN local_chapter INTEGER NOT NULL DEFAULT 0 CHECK (local_chapter IN (0, 1));

-- An import item may be assigned to a local chapter instead of a listed one, with the number and
-- name the user confirmed.
ALTER TABLE chapter_import_items ADD COLUMN local_chapter INTEGER NOT NULL DEFAULT 0 CHECK (local_chapter IN (0, 1));
ALTER TABLE chapter_import_items ADD COLUMN local_number TEXT NULL CHECK (local_number IS NULL OR length(local_number) BETWEEN 1 AND 32);
ALTER TABLE chapter_import_items ADD COLUMN local_name TEXT NULL CHECK (local_name IS NULL OR length(local_name) BETWEEN 1 AND 512);
