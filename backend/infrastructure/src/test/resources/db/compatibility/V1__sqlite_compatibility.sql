CREATE TEMP TABLE connection_checks (
    foreign_keys INTEGER CHECK (foreign_keys = 1),
    journal_mode TEXT CHECK (journal_mode = 'wal'),
    busy_timeout INTEGER CHECK (busy_timeout = 5000)
);

INSERT INTO connection_checks
SELECT foreign_keys, journal_mode, timeout
FROM pragma_foreign_keys(), pragma_journal_mode(), pragma_busy_timeout();

DROP TABLE connection_checks;

CREATE TABLE compatibility_sources (
    id INTEGER PRIMARY KEY,
    source_id TEXT NOT NULL UNIQUE
);

CREATE TABLE compatibility_references (
    id INTEGER PRIMARY KEY,
    source_id TEXT NOT NULL REFERENCES compatibility_sources (source_id),
    upstream_id TEXT NOT NULL,
    reference_json TEXT NOT NULL,
    UNIQUE (source_id, upstream_id)
);

INSERT INTO compatibility_sources (source_id) VALUES ('fixture');
