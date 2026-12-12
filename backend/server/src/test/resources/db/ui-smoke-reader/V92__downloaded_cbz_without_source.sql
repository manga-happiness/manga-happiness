-- Disposable UI fixture applied only on the smoke restart: a completed CBZ download of a source that
-- is not installed, whose archive (with its manifest) the test wrote beforehand, so the reader is
-- checked against real application-shaped files without contacting any source. Never loaded by production.
INSERT INTO jobs (
    external_id, source_id, manga_id, chapter_id, manga_title, chapter_name, reference_json,
    save_cbz, split_tall, split_target, status, created_at, updated_at,
    source_page_count, output_file_count, revision
) VALUES (
    '${uiReaderJob}', 'test.gone', 'gone-work', 'gone-1', 'Gone work', 'Gone chapter', '{"id":"gone-1"}',
    1, 1, 4096, 'COMPLETED', 1, 1, 3, 3, 1
);

INSERT INTO downloaded_chapters (
    download_id, source_id, manga_id, chapter_id, chapter_number, manga_title, chapter_name,
    relative_path, format, file_count, bytes, origin, created_at
) VALUES (
    '${uiReaderJob}', 'test.gone', 'gone-work', 'gone-1', '1', 'Gone work', 'Gone chapter',
    '${uiReaderCbz}', 'CBZ', 3, ${uiReaderBytes}, 'DOWNLOADED', 1
);

-- The stored catalog chapter of that download carries its comments link, read without the source.
INSERT INTO mangas (source_id, external_id, reference_json, title, genres_json)
VALUES ('test.gone', 'gone-work', '{"id":"gone-work"}', 'Gone work', '[]');
INSERT INTO chapters (source_id, manga_id, external_id, reference_json, name, number, comments_url)
VALUES ('test.gone', 'gone-work', 'gone-1', '{"id":"gone-1"}', 'Gone chapter', '1', 'https://fixture.invalid/comments/gone-1');
