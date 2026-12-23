-- The one download folder of each work, recorded instead of recomputed at every download. A row names
-- a library work or, outside the library, a source work. Rows are created when a work first needs
-- them, so existing folders are unified after the upgrade, outside the migration.
CREATE TABLE work_folders (
    id INTEGER PRIMARY KEY CHECK (id BETWEEN 1 AND 2147483647),
    library_id TEXT REFERENCES server_library_entries (library_id) ON DELETE CASCADE,
    source_id TEXT,
    manga_id TEXT,
    name TEXT NOT NULL UNIQUE CHECK (length(name) BETWEEN 1 AND 255),
    series TEXT NOT NULL,
    target_name TEXT,
    target_series TEXT,
    CHECK ((library_id IS NULL) = (source_id IS NOT NULL)),
    CHECK ((source_id IS NULL) = (manga_id IS NULL)),
    CHECK ((target_name IS NULL) = (target_series IS NULL))
);

CREATE UNIQUE INDEX work_folders_library ON work_folders (library_id) WHERE library_id IS NOT NULL;

CREATE UNIQUE INDEX work_folders_source ON work_folders (source_id, manga_id) WHERE source_id IS NOT NULL;

-- A work has at most one downloaded chapter per canonical number, whatever its source or version.
-- First the numbers the durable lists give now, then only the most recent download of each number
-- stays; the others wait in download_candidates, where the server compares the files of all of them
-- before it deletes any.
UPDATE downloaded_chapters
SET chapter_number = (
    SELECT c.number_canonical
    FROM server_library_chapters AS c
    WHERE c.library_id = downloaded_chapters.library_id
        AND c.chapter_key = downloaded_chapters.chapter_key
        AND c.superseded_by IS NULL
        AND c.number_canonical IS NOT NULL
    ORDER BY c.available_at_source DESC, c.position
    LIMIT 1
)
WHERE chapter_key IS NOT NULL
    AND EXISTS (
        SELECT 1
        FROM server_library_chapters AS c
        WHERE c.library_id = downloaded_chapters.library_id
            AND c.chapter_key = downloaded_chapters.chapter_key
            AND c.superseded_by IS NULL
            AND c.number_canonical IS NOT NULL
    );

CREATE TEMP TABLE repeated_downloads AS
SELECT id
FROM (
    SELECT
        id,
        row_number() OVER (
            PARTITION BY library_id, CASE WHEN library_id IS NULL THEN source_id END, CASE WHEN library_id IS NULL THEN manga_id END, chapter_number
            ORDER BY created_at DESC, download_id DESC
        ) AS copy
    FROM downloaded_chapters
    WHERE chapter_number IS NOT NULL
)
WHERE copy > 1;

INSERT OR IGNORE INTO download_candidates (
    download_id, library_id, chapter_key, source_id, manga_id, chapter_id, chapter_number, manga_title, chapter_name,
    output_path, format, file_count, bytes, origin, created_at, admitted_at, sequence
)
SELECT
    download_id, library_id, chapter_key, source_id, manga_id, chapter_id, chapter_number, manga_title, chapter_name,
    relative_path, format, file_count, bytes, origin, created_at, created_at, 0
FROM downloaded_chapters
WHERE id IN (SELECT id FROM repeated_downloads)
ORDER BY id;

DELETE FROM downloaded_chapters WHERE id IN (SELECT id FROM repeated_downloads);

DROP TABLE repeated_downloads;

CREATE UNIQUE INDEX downloaded_chapters_number
    ON downloaded_chapters (library_id, chapter_number) WHERE library_id IS NOT NULL AND chapter_number IS NOT NULL;

CREATE UNIQUE INDEX downloaded_chapters_source_number
    ON downloaded_chapters (source_id, manga_id, chapter_number) WHERE library_id IS NULL AND chapter_number IS NOT NULL;
