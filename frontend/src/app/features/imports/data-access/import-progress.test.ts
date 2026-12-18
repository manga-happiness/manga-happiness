import '@angular/compiler';
import { readFileSync } from 'node:fs';
import { describe, expect, it } from 'vitest';
import type { ImportItem, ImportOutcome } from '../../../core/api/chapter-import.models.js';
import { importProgress, percentOf } from './import-progress.js';

const read = (path: string) => readFileSync(new URL(path, import.meta.url), 'utf8');
const catalog = (language: string) => JSON.parse(read(`../../../../i18n/${language}.json`)) as Record<string, string>;

const item = (id: string, position: number, change: Partial<ImportItem> = {}): ImportItem => ({
  id,
  position,
  path: `${id}.cbz`,
  name: id,
  kind: 'ARCHIVE',
  bytes: 1,
  imageCount: 1,
  invalidReason: null,
  identity: null,
  comicSeries: null,
  comicNumber: null,
  folderTitle: null,
  chapterName: id,
  number: null,
  suggestedLibraryId: null,
  suggestionLayer: null,
  assignment: null,
  chapter: null,
  marked: true,
  conflict: false,
  result: null,
  ...change,
});

const into = (libraryId: string) => ({ assignment: { libraryId, chapterId: 'c', origin: 'USER' as const, chapterChosen: false } });
const outcome = (value: ImportOutcome) => ({ result: { outcome: value, reason: null, jobId: null } });

describe('import progress', () => {
  it('counts the marked chapters and their works before anything is applied', () => {
    const progress = importProgress({
      items: [
        item('a1', 0, into('lib-a')),
        item('a2', 1, into('lib-a')),
        item('b1', 2, into('lib-b')),
        item('skipped', 3, { ...into('lib-c'), marked: false }),
        item('invalid', 4, { invalidReason: 'NO_IMAGES' }),
      ],
    });

    expect(progress).toEqual({
      works: { done: 0, total: 2 },
      chapters: { done: 0, total: 3 },
      currentLibraryId: 'lib-a',
      perWork: [
        { libraryId: 'lib-a', done: 0, total: 2 },
        { libraryId: 'lib-b', done: 0, total: 1 },
      ],
    });
  });

  it('finishes a work only once every chapter of it has a result, whatever the outcome', () => {
    const items = [
      item('b1', 2, { ...into('lib-b'), ...outcome('IMPORTED') }),
      item('a1', 0, { ...into('lib-a'), ...outcome('IMPORTED') }),
      item('a2', 1, { ...into('lib-a'), ...outcome('FAILED') }),
      item('c1', 3, into('lib-c')),
      item('c2', 4, into('lib-c')),
      // Unmarked and invalid items get a result first but are never imported.
      item('skipped', 5, { ...into('lib-d'), marked: false, ...outcome('SKIPPED') }),
    ];

    expect(importProgress({ items })).toEqual({
      works: { done: 2, total: 3 },
      chapters: { done: 3, total: 5 },
      currentLibraryId: 'lib-c',
      // Each work keeps its own count, in the order the server applies them.
      perWork: [
        { libraryId: 'lib-a', done: 2, total: 2 },
        { libraryId: 'lib-b', done: 1, total: 1 },
        { libraryId: 'lib-c', done: 0, total: 2 },
      ],
    });
    expect(importProgress({ items: items.map((entry) => ({ ...entry, ...outcome('IMPORTED') })) })).toMatchObject({
      works: { done: 3, total: 3 },
      chapters: { done: 5, total: 5 },
      currentLibraryId: null,
    });
  });

  it('follows the order the server applies the items in', () => {
    const progress = importProgress({ items: [item('late', 1, into('lib-b')), item('early', 0, into('lib-a'))] });

    expect(progress.currentLibraryId).toBe('lib-a');
  });

  it('counts an item without a work as a work of its own', () => {
    expect(importProgress({ items: [item('x', 0), item('y', 1, outcome('FAILED'))] }).works).toEqual({ done: 1, total: 2 });
  });

  it('turns a count into a bounded percentage', () => {
    expect(percentOf({ done: 0, total: 0 })).toBe(0);
    expect(percentOf({ done: 1, total: 3 })).toBe(33);
    expect(percentOf({ done: 3, total: 3 })).toBe(100);
  });

  it('shows both counts as text, with the same keys and parameters in both languages', () => {
    const html = read('../import-progress/import-progress.html');
    const keys = ['current', 'works', 'worksText', 'chapters', 'chaptersText', 'perWork', 'noWork'].map((key) => `imports.progress.${key}`);

    // Shown as text and as the bar's accessible value: the works once, the chapters overall and per work.
    expect(html.split(`'imports.progress.worksText'`)).toHaveLength(3);
    expect(html.split(`'imports.progress.chaptersText'`)).toHaveLength(5);

    expect(html).toContain('[attr.aria-valuetext]');

    const parameters = (text: string | undefined) => [...(text ?? '').matchAll(/\{\{(\w+)\}\}/g)].map((match) => match[1]).sort();

    for (const key of keys) {
      expect(catalog('pt-br')[key], key).toBeTruthy();
      expect(parameters(catalog('en-us')[key]), key).toEqual(parameters(catalog('pt-br')[key]));
    }

    expect(catalog('pt-br')['imports.progress.chaptersText']).toBe('{{done}} de {{total}} capítulos');
    expect(catalog('en-us')['imports.progress.worksText']).toBe('{{done}} of {{total}} works');
  });
});
