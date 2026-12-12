-- Disposable UI fixture applied only on the smoke restart: the controlled download becomes a completed
-- one whose output folder (with its manifest) the test wrote beforehand, so storage cleanup runs
-- against real application-shaped files. Never loaded by production.
UPDATE jobs
SET status = 'COMPLETED', error_code = NULL, source_page_count = 1, output_file_count = 1, revision = revision + 1
WHERE external_id = '${uiJobId}';

INSERT INTO downloaded_chapters (
    download_id, library_id, chapter_key, source_id, manga_id, chapter_id, chapter_number,
    manga_title, chapter_name, relative_path, format, file_count, bytes, origin, created_at
)
SELECT external_id, library_id, chapter_key, source_id, manga_id, chapter_id, chapter_number,
    manga_title, chapter_name, '${uiOutputPath}', 'FOLDER', 1, 3000, 'DOWNLOADED', updated_at
FROM jobs
WHERE external_id = '${uiJobId}';
