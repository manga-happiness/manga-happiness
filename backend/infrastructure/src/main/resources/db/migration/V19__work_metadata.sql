-- What people choose for a library work, apart from what its source says. The snapshot holds the
-- source's values from now on; a title kept by an earlier migration is still inside it until the
-- next refresh of the details.
ALTER TABLE server_library_entries ADD COLUMN kept_description TEXT;
ALTER TABLE server_library_entries ADD COLUMN metadata_revision INTEGER NOT NULL DEFAULT 1 CHECK (metadata_revision >= 1);

-- The alternative names of each work. They come with the next refresh of its details: no source is
-- queried only to obtain them.
CREATE TABLE server_library_titles (
    id INTEGER PRIMARY KEY CHECK (id BETWEEN 1 AND 2147483647),
    library_id TEXT NOT NULL REFERENCES server_library_entries (library_id) ON DELETE CASCADE,
    title TEXT NOT NULL CHECK (length(title) > 0),
    folded TEXT NOT NULL,
    origin TEXT NOT NULL CHECK (origin IN ('SOURCE', 'MANUAL')),
    removed INTEGER NOT NULL DEFAULT 0 CHECK (removed IN (0, 1)),
    position INTEGER NOT NULL CHECK (position >= 0),
    UNIQUE (library_id, folded),
    CHECK (removed = 0 OR origin = 'SOURCE')
);

-- A cover a person uploaded or kept in a migration, which no change at the source replaces.
ALTER TABLE server_library_covers ADD COLUMN chosen INTEGER NOT NULL DEFAULT 0 CHECK (chosen IN (0, 1));

-- What a server import of a Mihon or Komikku backup keeps of each work until it admits it: the
-- customized name and description and the alternative names, as JSON.
ALTER TABLE mihon_import_works ADD COLUMN customization TEXT;
