import { readFileSync } from 'node:fs';
import { describe, expect, it } from 'vitest';
import type { Chapter } from '../../../core/api/catalog.models.js';
import { chapterThumbnail } from './chapter-thumbnail.js';

const read = (path: string) => readFileSync(new URL(path, import.meta.url), 'utf8');
const catalog = (language: string) => JSON.parse(read(`../../../../i18n/${language}.json`)) as Record<string, string>;
const chapter = (thumbnailUrl?: string | null): Chapter => ({
  id: 'c1',
  name: 'Capítulo 1',
  number: '1',
  readingOrder: 0,
  uploadedAt: null,
  url: null,
  ...(thumbnailUrl === undefined ? {} : { thumbnailUrl }),
});

describe('chapter thumbnails', () => {
  it('show the link of a chapter that has one and nothing otherwise', () => {
    const link = 'api/library/entries/lib-1/chapters/c1/thumbnail?v=abc';

    expect(chapterThumbnail(chapter(link), new Set())).toBe(link);
    expect(chapterThumbnail(chapter(), new Set())).toBeNull();
    expect(chapterThumbnail(chapter(null), new Set())).toBeNull();
  });

  it('leave the row without an image once loading failed', () => {
    const link = 'api/catalog/s/m/chapters/c1/thumbnail';

    expect(chapterThumbnail(chapter(link), new Set([link]))).toBeNull();
    // A new address (a replaced copy) is tried again.
    expect(chapterThumbnail(chapter(`${link}?v=new`), new Set([link]))).toBe(`${link}?v=new`);
  });

  it('are requested lazily, in a fixed box, only for the rows of the current page', () => {
    const html = read('./manga-details.html');
    const scss = read('./manga-details.scss');
    const component = read('./manga-details.ts');
    const row = html.slice(html.indexOf('@for (chapter of pageChapters(); track chapter.id)'));

    expect(row).toContain('@let thumbnail = chapterThumbnail(chapter, failedThumbnails());');
    expect(row.indexOf('class="chapter-thumbnail"')).toBeGreaterThan(0);
    expect(row).toContain('loading="lazy"');
    expect(row).toContain('(error)="thumbnailFailed(thumbnail)"');
    expect(scss).toMatch(/\.chapter-thumbnail \{[^}]*width: 40px;[^}]*height: 56px;[^}]*object-fit: cover;/);
    expect(component).toContain('protected readonly failedThumbnails = this.failedThumbnailLinks.asReadonly();');
  });

  it('are named in both languages', () => {
    expect(catalog('pt-br')['catalog.chapterThumbnail']).toBe('Miniatura de {{name}}');
    expect(catalog('en-us')['catalog.chapterThumbnail']).toBe('Thumbnail of {{name}}');
  });
});
