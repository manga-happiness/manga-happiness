-- Local copies of library chapter thumbnails, keyed by the work's library ID and the source's chapter ID
-- (both survive a baseline and a restore); their files are addressed by content.
CREATE TABLE server_library_chapter_thumbnails (
    id INTEGER PRIMARY KEY CHECK (id BETWEEN 1 AND 2147483647),
    library_id TEXT NOT NULL REFERENCES server_library_entries (library_id) ON DELETE CASCADE,
    chapter_id TEXT NOT NULL,
    sha256 TEXT NOT NULL CHECK (length(sha256) = 64),
    content_type TEXT NOT NULL,
    bytes INTEGER NOT NULL CHECK (bytes BETWEEN 1 AND 8388608),
    source_thumbnail_url TEXT NOT NULL,
    stored_at INTEGER NOT NULL,
    UNIQUE (library_id, chapter_id)
);

CREATE INDEX server_library_chapter_thumbnails_sha256 ON server_library_chapter_thumbnails (sha256);
