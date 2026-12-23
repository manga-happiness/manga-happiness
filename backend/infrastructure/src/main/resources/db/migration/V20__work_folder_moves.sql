-- The folder of a work keeps the name it got when it was created: the columns of a pending rename go.
CREATE TABLE work_folders_named_once (
    id INTEGER PRIMARY KEY CHECK (id BETWEEN 1 AND 2147483647),
    library_id TEXT REFERENCES server_library_entries (library_id) ON DELETE CASCADE,
    source_id TEXT,
    manga_id TEXT,
    name TEXT NOT NULL UNIQUE CHECK (length(name) BETWEEN 1 AND 255),
    series TEXT NOT NULL,
    CHECK ((library_id IS NULL) = (source_id IS NOT NULL)),
    CHECK ((source_id IS NULL) = (manga_id IS NULL))
);

INSERT INTO work_folders_named_once (id, library_id, source_id, manga_id, name, series)
SELECT id, library_id, source_id, manga_id, name, series
FROM work_folders;

DROP TABLE work_folders;

ALTER TABLE work_folders_named_once RENAME TO work_folders;

CREATE UNIQUE INDEX work_folders_library ON work_folders (library_id) WHERE library_id IS NOT NULL;

CREATE UNIQUE INDEX work_folders_source ON work_folders (source_id, manga_id) WHERE source_id IS NOT NULL;

-- The downloaded chapters waiting to be put in the folder of their work. Every current one waits once,
-- for this update; after that, only those an action leaves in another folder.
CREATE TABLE work_folder_moves (
    id INTEGER PRIMARY KEY CHECK (id BETWEEN 1 AND 2147483647),
    download_id TEXT NOT NULL UNIQUE REFERENCES downloaded_chapters (download_id) ON DELETE CASCADE
);

INSERT INTO work_folder_moves (download_id)
SELECT download_id
FROM downloaded_chapters
ORDER BY id;
