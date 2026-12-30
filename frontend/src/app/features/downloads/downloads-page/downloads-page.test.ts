import '@angular/compiler';
import { readFileSync } from 'node:fs';
import { expect, it } from 'vitest';
import { errorCodeMessage } from '../../../core/api/api-errors.js';
import type { Job } from '../../../core/api/downloads.models.js';
import { JOB_ORIGINS } from '../../../core/api/downloads.models.js';
import { HISTORY_PAGE_SIZES, canRedo, originChoice, pageInRange, withLiveJobs } from '../data-access/download-history.js';

const read = (path: string) => readFileSync(new URL(path, import.meta.url), 'utf8');
const catalog = (language: string) => JSON.parse(read(`../../../../i18n/${language}.json`)) as Record<string, string>;

const job = (id: string, status: Job['status'], chapterId = id, completedPages = 0): Job => ({
  id,
  sourceId: 'source',
  mangaId: 'manga',
  chapterId,
  mangaTitle: 'Work',
  chapterName: `Chapter ${chapterId}`,
  mangaUrl: null,
  chapterUrl: null,
  coverUrl: null,
  status,
  completedPages,
  sourcePageCount: 4,
  outputFileCount: 0,
  errorCode: null,
  warning: null,
  interventionId: null,
  outputPath: null,
  saveAsCbz: true,
  splitTallImages: false,
  splitTargetHeightPx: 4096,
  revision: 1,
  createdAt: 1,
  updatedAt: 1,
});

it('offers only the origins of jobs: imported and restored chapters are never jobs', () => {
  expect(JOB_ORIGINS).toEqual(['MANUAL', 'AUTOMATIC', 'READAHEAD']);
  expect(originChoice('READAHEAD', JOB_ORIGINS)).toBe('READAHEAD');
  expect(originChoice('AUTOMATIC', JOB_ORIGINS)).toBe('AUTOMATIC');
  expect(originChoice('IMPORTED', JOB_ORIGINS)).toBe('ALL');

  for (const language of ['pt-br', 'en-us']) {
    const texts = catalog(language);

    for (const origin of ['ALL', ...JOB_ORIGINS]) {
      expect(texts[`downloads.origin.${origin}`], `${language} ${origin}`).toBeTruthy();
    }

    expect(texts['downloads.origin.IMPORTED']).toBeUndefined();
  }

  expect(read('./downloads-page.html')).not.toContain("'IMPORTED'");
});

it('pages the history on the server and keeps the page in range when jobs leave it', () => {
  expect(HISTORY_PAGE_SIZES).toEqual([20, 50, 100]);
  expect(pageInRange(3, 20, 45)).toBe(3);
  expect(pageInRange(3, 20, 40)).toBe(2);
  expect(pageInRange(2, 20, 0)).toBe(1);
  const html = read('./downloads-page.html');

  expect(html).toContain('@for (job of history.jobs(); track job.id)');
  expect(html).toContain('[totalRecords]="history.history()?.total ?? 0"');
});

it('shows unfinished jobs of the page with their live progress', () => {
  const page = [job('a', 'DOWNLOADING', 'c1', 1), job('b', 'COMPLETED')];
  const live = [job('a', 'DOWNLOADING', 'c1', 3)];

  expect(withLiveJobs(page, live).map((item) => item.completedPages)).toEqual([3, 0]);
});

it('offers to download again a failed or cancelled job only while nothing else downloads its chapter', () => {
  expect(canRedo(job('failed', 'FAILED', 'c1'), [])).toBe(true);
  expect(canRedo(job('cancelled', 'CANCELLED', 'c1'), [])).toBe(true);
  expect(canRedo(job('done', 'COMPLETED', 'c1'), [])).toBe(false);
  expect(canRedo(job('failed', 'FAILED', 'c1'), [job('active', 'QUEUED', 'c1')])).toBe(false);
  expect(canRedo(job('failed', 'FAILED', 'c1'), [job('other', 'QUEUED', 'c2')])).toBe(true);
});

it('names the history actions in both languages and confirms only the clearing', () => {
  const html = read('./downloads-page.html');
  const component = read('./downloads-page.ts');

  expect(html).toContain("'downloads.redoChapter' | translate: { name: job.chapterName }");
  expect(html).toContain('[pTooltip]="\'downloads.redo\' | translate"');
  expect(html).toContain('[pTooltip]="\'downloads.removeFromHistory\' | translate"');
  expect(html).toContain('(click)="remove(job)"');
  expect(component).toContain('this.confirmation.ask(');
  expect(component).toContain("header: 'downloads.clearHistoryTitle'");

  for (const language of ['pt-br', 'en-us']) {
    const texts = catalog(language);

    for (const key of [
      'downloads.redo',
      'downloads.redoChapter',
      'downloads.removeFromHistory',
      'downloads.removeChapterFromHistory',
      'downloads.clearHistory',
      'downloads.clearHistoryTitle',
      'downloads.clearHistoryConsequence',
      'downloads.keepHistory',
    ]) {
      expect(texts[key], `${language} ${key}`).toBeTruthy();
    }
  }

  expect(catalog('pt-br')['downloads.redo']).toBe('Baixar de novo');
  expect(catalog('pt-br')['downloads.removeFromHistory']).toBe('Remover do histórico');
  expect(catalog('pt-br')['downloads.clearHistory']).toBe('Limpar histórico');
  expect(catalog('pt-br')['downloads.clearHistoryConsequence']).toContain('{{count}}');
  expect(catalog('en-us')['downloads.clearHistoryConsequence']).toContain('{{count}}');
});

it('shows until when a chapter waits for its site, not as a failure, and lets a person try before', () => {
  const html = read('./downloads-page.html');

  expect(html).toMatch(/@if \(job\.waitsUntil; as until\) \{[^}]*data-job="waits-for-site"/);
  expect(html).toMatch(/@else if \(job\.errorCode\)/);
  expect(html).toMatch(/@if \(job\.waitsUntil && job\.status === 'QUEUED'\)[\s\S]{0,400}action\(job, 'retry'\)/);

  for (const language of ['pt-br', 'en-us']) {
    expect(catalog(language)['downloads.waitsForSite'], language).toContain('{{time}}');
    expect(catalog(language)['downloads.tryNowChapter'], language).toContain('{{name}}');
  }
});

it('explains the failure codes it knows and always shows the code', () => {
  const html = read('./downloads-page.html');

  expect(html).toContain('@if (failureReason(job); as reason)');
  expect(html).toContain('{{ job.errorCode }}');

  for (const code of [
    'BROWSER_FAILED',
    'BROWSER_LOST',
    'SERVER_BLOCKED',
    'SOURCE_LIMITED',
    'OPERATION_RESULT_EXPIRED',
    'INTERVENTION_EXPIRED',
    'CANCELLED',
    'INVALID_RESPONSE',
  ]) {
    const key = errorCodeMessage(code);

    expect(key, code).not.toBe('errors.generic');

    for (const language of ['pt-br', 'en-us']) {
      const texts = catalog(language) as Record<string, unknown>;
      const nested = key.split('.').reduce<unknown>((value, part) => (value as Record<string, unknown> | undefined)?.[part], texts);

      expect(texts[key] ?? nested, `${language} ${key}`).toBeTruthy();
    }
  }

  expect(errorCodeMessage('SOMETHING_ELSE')).toBe('errors.generic');
});
