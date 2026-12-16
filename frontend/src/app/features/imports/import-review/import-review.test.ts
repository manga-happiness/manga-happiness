import '@angular/compiler';
import { readFileSync } from 'node:fs';
import { describe, expect, it } from 'vitest';
import type { ImportItem } from '../../../core/api/chapter-import.models.js';
import { reasonKey } from '../data-access/import-texts.js';
import { reportGroups } from '../import-report/import-report.js';
import { IMPORT_TABLE_TEXTS, REVIEW_FILTERS, filtered, itemRow, itemStatus, localName, summary } from './import-review.js';

const read = (path: string) => readFileSync(new URL(path, import.meta.url), 'utf8');
const catalog = (language: string) => JSON.parse(read(`../../../../i18n/${language}.json`)) as Record<string, string>;

const item = (id: string, change: Partial<ImportItem> = {}): ImportItem => ({
  id,
  position: 0,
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

const assigned = (libraryId: string, chapterId: string) => ({ libraryId, chapterId, origin: 'USER' as const, chapterChosen: false });

describe('import review', () => {
  const items = [
    item('pending', { suggestedLibraryId: 'lib-a', suggestionLayer: 'MIHON' }),
    item('ready', { assignment: assigned('lib-a', 'c1') }),
    item('conflict', { assignment: assigned('lib-b', 'c2'), conflict: true }),
    item('invalid', { invalidReason: 'NO_IMAGES', marked: false }),
    item('unmarked', { marked: false, assignment: assigned('lib-b', 'c3') }),
  ];

  it('shows suggestions as pending until accepted and filters by what the server decided', () => {
    expect(items.map(itemStatus)).toEqual(['PENDING', 'ASSIGNED', 'CONFLICT', 'INVALID', 'UNMARKED']);
    expect(filtered(items, 'PENDING').map((entry) => entry.id)).toEqual(['pending']);
    expect(filtered(items, 'CONFLICTS').map((entry) => entry.id)).toEqual(['conflict']);
    expect(filtered(items, 'INVALID').map((entry) => entry.id)).toEqual(['invalid']);
    expect(filtered(items, 'ASSIGNED').map((entry) => entry.id)).toEqual(['ready']);
    expect(filtered(items, 'ALL')).toHaveLength(5);
  });

  it('summarizes the marked chapters by work for the confirmation', () => {
    expect(summary(items, { 'lib-a': 'Alpha', 'lib-b': 'Beta' })).toEqual([
      { title: 'Alpha', count: 1 },
      { title: 'Beta', count: 1 },
    ]);
  });

  it('names every control for assistive technology and keeps the replacement off unless chosen', () => {
    const html = read('./import-review.html');
    const table = read('../../../shared/ui/chapter-assignment-table/chapter-assignment-table.html');

    expect(IMPORT_TABLE_TEXTS).toMatchObject({
      selectItem: 'imports.selectItem',
      markItem: 'imports.markItem',
      chapterFor: 'imports.chapterFor',
      acceptFor: 'imports.acceptFor',
      selectVisible: 'imports.selectVisible',
    });

    for (const key of ['selectItem', 'markItem', 'chapterFor', 'acceptFor', 'selectVisible']) {
      expect(table).toContain(`[attr.aria-label]="texts().${key} | translate`);
    }

    expect(table).toContain('<caption class="sr-only">');
    expect(html).toContain('<app-chapter-assignment-table');
    expect(html).toContain('[checked]="session.replaceExisting"');
    expect(html).toContain("'imports.replaceExisting' | translate");
    expect(html).toContain('[disabled]="blockers().length > 0 || imports.busy()"');
    // Suggestions have their own style and are never shown as the assigned work.
    expect(table).toMatch(/@else if \(row\.suggestion; as suggestion\)[\s\S]*class="suggestion"/);
  });

  it('groups the report by outcome and translates every reason', () => {
    const report = [
      item('a', { result: { outcome: 'IMPORTED', reason: null, jobId: 'j' } }),
      item('b', { result: { outcome: 'SKIPPED', reason: 'ALREADY_DOWNLOADED', jobId: null } }),
      item('c', { result: { outcome: 'FAILED', reason: 'INVALID_IMAGE_BYTES', jobId: null } }),
      item('d', { result: { outcome: 'INVALID', reason: 'ARCHIVE_UNSAFE_ENTRY', jobId: null } }),
    ];

    expect(reportGroups(report).map((group) => group.outcome)).toEqual(['IMPORTED', 'SKIPPED', 'INVALID', 'FAILED']);
    expect(reasonKey('SOMETHING_NEW')).toBe('imports.reason.UNKNOWN');

    for (const language of ['pt-br', 'en-us']) {
      const texts = catalog(language);

      for (const code of ['ALREADY_DOWNLOADED', 'INVALID_IMAGE_BYTES', 'ARCHIVE_UNSAFE_ENTRY', 'UNKNOWN']) {
        expect(texts[reasonKey(code === 'UNKNOWN' ? null : code)], `${language} ${code}`).toBeTruthy();
      }

      for (const filter of REVIEW_FILTERS) {
        expect(texts[`imports.filters.${filter}`]).toContain('{{count}}');
      }
    }
  });

  it('has the same import texts and parameters in both languages', () => {
    const portuguese = catalog('pt-br');
    const english = catalog('en-us');
    const keys = (texts: Record<string, string>) =>
      Object.keys(texts)
        .filter((key) => key.startsWith('imports.'))
        .sort();
    const parameters = (text: string) => [...text.matchAll(/{{\s*(\w+)\s*}}/g)].map((match) => match[1]).sort();

    expect(keys(portuguese)).toEqual(keys(english));

    for (const key of keys(english)) {
      expect(parameters(portuguese[key]!), key).toEqual(parameters(english[key]!));
    }

    expect(portuguese['imports.replaceExisting']).toBe('Substituir capítulos de mesmo número já baixados');
  });
});

describe('import rows of the shared table', () => {
  const title = (id: string) => `Work ${id}`;

  it('shows an assignment as the work and a suggestion only apart from it', () => {
    const chosen = itemRow(item('a', { assignment: { ...assigned('lib-1', 'c-1'), origin: 'MANIFEST' } }), title, [
      { id: 'c-1', name: 'Ch 1', previousVersion: false, local: false },
    ]);

    expect(chosen.work).toEqual({ title: 'Work lib-1', notes: [{ key: 'imports.byManifest' }] });
    expect(chosen.suggestion).toBeNull();
    expect(chosen.chapters).toEqual([
      { id: 'c-1', name: 'Ch 1', previousVersion: false, local: false, lookup: { libraryId: 'lib-1', chapterId: 'c-1' } },
    ]);
    expect(chosen.local).toBeNull();
    // A listed chapter can still be traded for a local one, starting from what the analysis read.
    expect(chosen.localDraft).toEqual({ number: null, name: 'a' });
    expect(chosen.status).toEqual({ key: 'imports.status.ASSIGNED', tone: 'complete' });

    const suggested = itemRow(item('b', { suggestedLibraryId: 'lib-2', suggestionLayer: 'NAME' }), title, []);

    expect(suggested.work).toBeNull();
    expect(suggested.suggestion).toMatchObject({ label: { key: 'imports.suggested', params: { title: 'Work lib-2' } }, acceptable: true });
    expect(suggested.chapters).toBeNull();
  });

  it('offers a local chapter, filled in, when the work lists none for the item', () => {
    const local = { number: '5', name: 'Capítulo 5' };
    const row = itemRow(
      item('d', { number: '5', assignment: { libraryId: 'lib-1', chapterId: null, origin: 'USER', chapterChosen: false, local } }),
      title,
      [{ id: 'c-1', name: 'Ch 1 (imported)', previousVersion: false, local: true }],
    );

    expect(
      itemStatus(item('d', { assignment: { libraryId: 'lib-1', chapterId: null, origin: 'USER', chapterChosen: false, local } })),
    ).toBe('ASSIGNED');
    expect(row.chapterId).toBeNull();
    expect(row.local).toEqual(local);
    expect(row.localDraft).toEqual(local);
    expect(row.chapters?.[0]?.local).toBe(true);
    expect(IMPORT_TABLE_TEXTS.local?.choice).toBe('imports.localChapter.choice');
    expect(
      summary([item('d', { assignment: { libraryId: 'lib-1', chapterId: null, origin: 'USER', chapterChosen: false, local } })], {}),
    ).toEqual([{ title: 'lib-1', count: 1 }]);
  });

  it('names a new local chapter of an archive by its ComicInfo title, otherwise by the chapter name', () => {
    expect(localName(item('e', { comicTitle: ' A Carta ', chapterName: 'file name' }))).toBe('A Carta');
    expect(localName(item('f', { comicTitle: null, chapterName: 'file name' }))).toBe('file name');
    expect(localName(item('g', { kind: 'FOLDER', comicTitle: 'A Carta', chapterName: 'Cap 7' }))).toBe('Cap 7');
  });

  it('keeps invalid items without a work or suggestion and with their reason', () => {
    const invalid = itemRow(item('c', { invalidReason: 'NO_IMAGES', suggestedLibraryId: 'lib-2' }), title, []);

    expect(invalid.suggestion).toBeNull();
    expect(invalid.noWork).toBeNull();
    expect(invalid.markDisabled).toBe(true);
    expect(invalid.statusNotes).toEqual([{ key: reasonKey('NO_IMAGES') }]);
    expect(invalid.status.tone).toBe('failed');
  });
});
