-- After the backup, the origin of pt.toonlivre was removed: the installation lost its repository link
-- and keeps only the repository address as its origin.
UPDATE source_installations SET repository_id = NULL, origin_url = 'https://repo.example/index.json' WHERE source_id = 'pt.toonlivre';
