-- A finished chapter import keeps only the files of the items that failed, for a retry, and its
-- uploaded bytes count only those. Imports that finished before had every file deleted already.
UPDATE chapter_import_sessions SET uploaded_bytes = 0, uploaded_files = 0 WHERE state IN ('DONE', 'CANCELLED', 'DISCARDED');
