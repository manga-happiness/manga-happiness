-- The `Title` of an import item's `ComicInfo.xml`: the name a local chapter of an archive starts from.
ALTER TABLE chapter_import_items ADD COLUMN comic_title TEXT NULL CHECK (comic_title IS NULL OR length(comic_title) <= 512);
