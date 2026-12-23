import { readFileSync } from 'node:fs';
import { describe, expect, it } from 'vitest';
import type { Chapter } from '../../../core/api/catalog.models.js';
import { readableChapterRoute } from '../../../core/reader/reader-route.js';
import type { ChapterDownloadState } from '../data-access/chapter-downloads.js';
import { chapterRowState, earlierVersions, latestVersionId, latestVersionName } from './chapter-files.js';

const read = (path: string) => readFileSync(new URL(path, import.meta.url), 'utf8');
const catalog = (language: string) => JSON.parse(read(`../../../../i18n/${language}.json`)) as Record<string, string>;

/** The source changed the ID of chapter 225; its files were downloaded under the previous ID. */
const chapter: Chapter = {
  id: 'cap-225',
  sourceId: 'toon',
  mangaId: 'opm',
  name: 'Capítulo 225',
  number: '225',
  readingOrder: 0,
  uploadedAt: null,
  url: null,
  downloaded: true,
  downloadedPreviousVersion: true,
  replaced: [{ id: 'opm/cap-225', name: 'Capítulo 225', number: '225', sourceId: 'toon', mangaId: 'opm', downloaded: true }],
};

const states = (entries: [string, ChapterDownloadState][]) => new Map(entries);

describe('files of a previous version', () => {
  it('make the chapter row downloaded, with the downloaded chapter of those files', () => {
    // The server reads the downloaded chapter of the chapter key for the current version and says it holds a previous one.
    const previous: ChapterDownloadState = { kind: 'downloaded', downloadId: 'job-previous', previousVersion: true };
    const row = chapterRowState(chapter, states([['cap-225', previous]]));

    expect(row).toEqual({ state: previous, previousVersion: true, readId: 'cap-225' });
    // Downloads made before keeping their own chapter id are recognized too.
    expect(
      chapterRowState(chapter, states([['opm/cap-225', { kind: 'downloaded', downloadId: 'job-previous', previousVersion: false }]]))
        .previousVersion,
    ).toBe(true);
    // Read from those files without the source.
    expect(readableChapterRoute({ chapter, work: { sourceId: 'toon', id: 'opm' }, downloaded: true, online: false })).toBe(
      '/read/toon/opm/cap-225',
    );
  });

  it('give way to this version once it is being downloaded or downloaded', () => {
    const previous: [string, ChapterDownloadState] = [
      'opm/cap-225',
      { kind: 'downloaded', downloadId: 'job-previous', previousVersion: false },
    ];

    expect(chapterRowState(chapter, states([previous, ['cap-225', { kind: 'active', percent: 40, jobId: 'job-40' }]]))).toEqual({
      state: { kind: 'active', percent: 40, jobId: 'job-40' },
      previousVersion: false,
      readId: 'cap-225',
    });
    expect(
      chapterRowState(chapter, states([previous, ['cap-225', { kind: 'downloaded', downloadId: 'job-current', previousVersion: false }]])),
    ).toEqual({
      state: { kind: 'downloaded', downloadId: 'job-current', previousVersion: false },
      previousVersion: false,
      readId: 'cap-225',
    });
    expect(chapterRowState(chapter, states([]))).toEqual({ state: undefined, previousVersion: false, readId: 'cap-225' });
    // A previous version still being downloaded does not stand for the chapter.
    expect(chapterRowState(chapter, states([['opm/cap-225', { kind: 'active', percent: null, jobId: 'job-null' }]])).state).toBeUndefined();
  });

  it('of a variant that is not the latest make the row downloaded until the latest variant is downloaded', () => {
    // Only "224" was downloaded; the source also lists "224v2", the latest variant.
    const variant: Chapter = {
      id: 'cap-224',
      name: 'Capítulo 224',
      number: '224',
      readingOrder: 1,
      uploadedAt: null,
      url: null,
      downloaded: true,
      downloadedPreviousVersion: true,
      latestVersionId: 'cap-224v2',
      variants: [{ id: 'cap-224v2', name: 'Capítulo 224v2', number: '224', sourceId: 'toon', mangaId: 'opm', downloaded: false }],
    };
    const own: [string, ChapterDownloadState] = ['cap-224', { kind: 'downloaded', downloadId: 'job-224', previousVersion: false }];

    expect(chapterRowState(variant, states([own]))).toEqual({ state: own[1], previousVersion: true, readId: 'cap-224' });
    expect(latestVersionId(variant)).toBe('cap-224v2');
    // The warning names the latest version.
    expect(latestVersionName(variant)).toBe('Capítulo 224v2');
    expect(chapterRowState(variant, states([own, ['cap-224v2', { kind: 'active', percent: 10, jobId: 'job-10' }]]))).toEqual({
      state: { kind: 'active', percent: 10, jobId: 'job-10' },
      previousVersion: false,
      readId: 'cap-224',
    });
    expect(
      chapterRowState(variant, states([own, ['cap-224v2', { kind: 'downloaded', downloadId: 'job-224v2', previousVersion: false }]])),
    ).toEqual({
      state: { kind: 'downloaded', downloadId: 'job-224v2', previousVersion: false },
      previousVersion: false,
      readId: 'cap-224v2',
    });
    // Without a latest variant, the latest version is the row's own chapter.
    expect(latestVersionId(chapter)).toBe('cap-225');
    // Every variant older than the latest is offered for download, each on its own.
    const three: Chapter = {
      ...variant,
      id: 'cap-224v3',
      name: 'Capítulo 224v3',
      latestVersionId: 'cap-224v3',
      variants: [
        {
          id: 'cap-224v2',
          name: 'Capítulo 224v2',
          number: '224',
          sourceId: 'toon',
          mangaId: 'opm',
          downloaded: false,
          availableAtSource: true,
        },
        { id: 'cap-224', name: 'Capítulo 224', number: '224', sourceId: 'toon', mangaId: 'opm', downloaded: true, availableAtSource: true },
      ],
    };

    expect(earlierVersions(three).map((item) => item.id)).toEqual(['cap-224v2', 'cap-224']);
    // The latest variant has its own menu item, so it is not repeated.
    expect(earlierVersions(variant)).toEqual([]);
    expect(earlierVersions(chapter)).toEqual([]);
    // A previous version of the same chapter (the source changed its ID) needs no other name.
    expect(latestVersionName(chapter)).toBeNull();
    expect(latestVersionName({ ...chapter, latestVersionId: 'cap-225' })).toBeNull();
  });

  it('are pointed out on the row, and the chapter menu offers to download this version', () => {
    const html = read('./manga-details.html');
    const component = read('./manga-details.ts');

    expect(html).toContain('@let state = row?.state;');
    expect(html).toContain('@if (row?.previousVersion)');
    expect(html).toContain("'catalog.previousVersionFiles' | translate");
    expect(html).toContain("'catalog.previousVersionFilesLatest' | translate: { name: latestName }");
    expect(component).toContain("translate('catalog.downloadCurrentVersion')");
    expect(component).toContain('rows.get(chapter.id)?.previousVersion');
    expect(component).toContain('command: () => this.downloadLatest(chapter)');
    expect(html).toContain('@for (variant of chapter.variants; track variant.id)');
    expect(component).toContain("'catalog.downloadEarlierVersion'");
    expect(component).toContain("states.get(chapter.id)?.kind === 'downloaded'");
    expect(component).toContain('variant.availableAtSource === false || states.has(variant.id)');
  });

  it('are named in both languages', () => {
    expect(catalog('pt-br')['catalog.previousVersionFiles']).toBe('Arquivos de uma versão anterior');
    expect(catalog('en-us')['catalog.previousVersionFiles']).toBe('Files from a previous version');
    expect(catalog('pt-br')['catalog.downloadCurrentVersion']).toBe('Baixar versão mais atual (substitui a baixada)');
    expect(catalog('en-us')['catalog.downloadCurrentVersion']).toBe('Download the latest version (replaces the downloaded one)');
    expect(catalog('pt-br')['catalog.otherVariant']).toBe('Outra versão: {{name}}');
    expect(catalog('pt-br')['catalog.downloadEarlierVersion']).toBe('Baixar versão anterior: {{name}}');
    expect(catalog('en-us')['catalog.downloadEarlierVersion']).toBe('Download earlier version: {{name}}');
    expect(catalog('pt-br')['catalog.previousVersionFilesLatest']).toBe('Arquivos de uma versão anterior · Versão atual: {{name}}');
    expect(catalog('en-us')['catalog.previousVersionFilesLatest']).toBe('Files from a previous version · Latest version: {{name}}');
    expect(catalog('en-us')['catalog.otherVariant']).toBe('Other version: {{name}}');
  });
});
