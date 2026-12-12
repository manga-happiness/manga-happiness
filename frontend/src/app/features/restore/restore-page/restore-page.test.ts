import '@angular/compiler';
import { DOCUMENT, Injector, runInInjectionContext } from '@angular/core';
import { ActivatedRoute, Router, convertToParamMap } from '@angular/router';
import { expect, it, vi } from 'vitest';
import { CatalogApi } from '../../../core/api/catalog-api.js';
import { RestoreApi } from '../../../core/api/restore-api.js';
import { ChapterStatusResults } from '../../../core/library/chapter-status-results.js';
import {
  stepsOf,
  type RestoreOutput,
  type RestoreOverview,
  type RestoreSession,
  type RestoreWork,
} from '../../../core/api/restore.models.js';
import { Confirmation } from '../../../shared/ui/confirmation.js';
import { RestoreWizard } from '../data-access/restore-wizard.js';
import { RestorePage, assignable, outputRow } from './restore-page.js';

const work: RestoreWork = {
  libraryId: 'lib-a',
  title: 'Obra A',
  sourceId: 'pt.a',
  mangaId: 'm-a',
  selected: true,
  targetSourceId: 'pt.a',
  targetMangaId: 'm-a',
  targetTitle: null,
  chapters: [{ chapterId: 'c-1', name: 'Capítulo 1', number: '1' }],
};

const session: RestoreSession = {
  id: 's-1',
  step: 'CONFIRM',
  keepDownloads: true,
  createdAt: 1,
  header: null,
  counts: {},
  pending: [],
  sources: [
    {
      sourceId: 'pt.a',
      repositoryUrl: 'https://repo',
      backupVersion: '1',
      offeredVersion: '1',
      installedVersion: '1',
      state: 'INSTALLED',
      reason: null,
    },
  ],
  works: [work, { ...work, libraryId: 'lib-b', title: 'Obra B', selected: false }],
  outputs: [],
  deletions: 5,
  account: null,
  options: { keepAccount: true, keptAccountGroups: [], keepSecrets: false, uninstallUnlisted: false },
  impact: { removed: {}, sessionsEnding: 2, administrator: true, serverDefaultsDiscarded: ['Pausado'], personalDefaultsDiscarded: [] },
};

/** The protected members the template uses, reached for the test. */
interface Page {
  step(): string;
  apply(): Promise<void>;
  restoredNotice(): boolean;
  startAnother(): Promise<boolean>;
}

/** The page's document, whose location the wizard replaces to start the application again. */
function fakeDocument() {
  return { location: { href: 'http://localhost/restore', replace: vi.fn() } };
}

async function open(overview: RestoreOverview, accept = true, query: Record<string, string> = {}) {
  const api = {
    overview: vi.fn(async () => overview),
    apply: vi.fn(async () => ({ ...overview, session: { ...session, step: 'APPLYING' } })),
    cancel: vi.fn(async () => null),
  };
  const confirmation = { ask: vi.fn(async () => accept) };
  const router = { navigate: vi.fn(async () => true) };
  const injector = Injector.create({
    providers: [
      RestoreWizard,
      { provide: ChapterStatusResults, useValue: { list: (matches: () => unknown[]) => ({ matches }) } },
      { provide: RestoreApi, useValue: api },
      { provide: CatalogApi, useValue: { sources: vi.fn(async () => []) } },
      { provide: Confirmation, useValue: confirmation },
      { provide: Router, useValue: router },
      { provide: ActivatedRoute, useValue: { snapshot: { queryParamMap: convertToParamMap(query) } } },
      { provide: DOCUMENT, useValue: fakeDocument() },
    ],
  });
  const page = runInInjectionContext(injector, () => new RestorePage()) as unknown as Page;

  await vi.waitFor(() => expect(api.overview).toHaveBeenCalled());

  return { api, page, confirmation, router };
}

it('resumes at the step the server kept after the browser closed', async () => {
  const { page } = await open({ session: { ...session, step: 'WORKS' }, report: null, undoAvailable: false });

  await vi.waitFor(() => expect(page.step()).toBe('WORKS'));
});

it('reports the restore on the page loaded again after the server came back, until another one starts', async () => {
  const report = { session: { ...session, step: 'REPORT' }, report: null, undoAvailable: true } as RestoreOverview;
  const { page, router } = await open(report, true, { restored: '1' });

  expect(page.restoredNotice()).toBe(true);
  await page.startAnother();
  expect(page.restoredNotice()).toBe(false);
  expect(router.navigate).toHaveBeenCalledWith([], expect.objectContaining({ queryParams: {}, replaceUrl: true }));

  const { page: plain } = await open(report);

  expect(plain.restoredNotice()).toBe(false);
});

it('confirms with the shared dialog, the counts of what is deleted, before applying', async () => {
  const { api, page, confirmation } = await open({ session, report: null, undoAvailable: false });

  await vi.waitFor(() => expect(page.step()).toBe('CONFIRM'));
  await page.apply();
  expect(confirmation.ask).toHaveBeenCalledWith(
    expect.objectContaining({
      header: 'restore.confirm.title',
      message: 'restore.confirm.message',
      params: { works: 1, skipped: 1, deletions: 5, sessions: 2 },
      destructive: true,
    }),
    expect.anything(),
  );
  expect(api.apply).toHaveBeenCalled();
  await vi.waitFor(() => expect(page.step()).toBe('APPLYING'));
});

it('never asks to apply a restore that would leave no administrator', async () => {
  const blocked = {
    ...session,
    impact: { removed: {}, sessionsEnding: 0, administrator: false, serverDefaultsDiscarded: [], personalDefaultsDiscarded: [] },
  };
  const { api, page, confirmation } = await open({ session: blocked, report: null, undoAvailable: false });

  await vi.waitFor(() => expect(page.step()).toBe('CONFIRM'));
  await page.apply();
  expect(confirmation.ask).not.toHaveBeenCalled();
  expect(api.apply).not.toHaveBeenCalled();
});

it('shows only the steps of the groups in the file', () => {
  const header = { createdAt: 1, origin: 'MANUAL', encrypted: false, applicationVersion: '1', schemaVersion: '2' };
  const settingsOnly = { ...session, step: 'ANALYSIS' as const, header: { ...header, groups: ['settings'] } };

  expect(stepsOf(settingsOnly)).toEqual(['FILE', 'SUMMARY', 'ANALYSIS', 'CONFIRM', 'REPORT']);
  const library = { ...settingsOnly, header: { ...header, groups: ['sources', 'server-library'] } };

  expect(stepsOf(library)).toEqual(['FILE', 'SUMMARY', 'ANALYSIS', 'SOURCES', 'WORKS', 'DOWNLOADS', 'CONFIRM', 'REPORT']);
  expect(stepsOf({ ...library, keepDownloads: false })).toEqual(['FILE', 'SUMMARY', 'ANALYSIS', 'SOURCES', 'WORKS', 'CONFIRM', 'REPORT']);
  expect(stepsOf(null)).toContain('SOURCES');
});

it('applies nothing when the dialog is refused', async () => {
  const { api, page } = await open({ session, report: null, undoAvailable: false }, false);

  await vi.waitFor(() => expect(page.step()).toBe('CONFIRM'));
  await page.apply();
  expect(api.apply).not.toHaveBeenCalled();
});

it('lets only pending, assigned and deleted outputs change and maps them to the shared table', () => {
  const output: RestoreOutput = {
    jobId: 'j',
    name: 'chapter-1-j',
    sourceId: 'pt.a',
    mangaId: 'm-a',
    chapterId: 'c-1',
    number: '1',
    state: 'LINKED',
    reason: null,
    libraryId: 'lib-a',
    targetChapterId: 'c-1',
    suggestedLibraryId: null,
    suggestedChapterId: null,
  };

  expect(assignable(output)).toBe(false);
  expect(assignable({ ...output, state: 'PENDING' })).toBe(true);
  // The download of a work the restore removes is always deleted.
  const removed = { ...output, state: 'DELETE' as const, reason: 'WORK_REMOVED' };

  expect(assignable(removed)).toBe(false);
  expect(outputRow(removed, [work]).statusNotes).toEqual([{ key: 'restore.downloads.reasons.WORK_REMOVED' }]);

  const linked = outputRow(output, [work]);

  expect(linked.selectable).toBe(false);
  expect(linked.work).toEqual({ title: 'Obra A', notes: [] });
  expect(linked.chapters).toBeNull();
  expect(linked.chapterNotes).toEqual([{ key: 'restore.downloads.chapterName', params: { name: 'Capítulo 1' }, tone: 'plain' }]);

  const pending = outputRow(
    {
      ...output,
      state: 'PENDING',
      reason: 'SOURCE_CHANGED',
      libraryId: null,
      targetChapterId: null,
      suggestedLibraryId: 'lib-a',
      suggestedChapterId: 'c-1',
    },
    [work],
  );

  expect(pending.work).toBeNull();
  expect(pending.statusNotes).toEqual([{ key: 'restore.downloads.reasons.SOURCE_CHANGED' }]);
  expect(pending.suggestion).toMatchObject({ title: 'Obra A', acceptable: true, label: { params: { chapter: 'Capítulo 1' } } });

  const assigned = outputRow({ ...output, state: 'ASSIGNED' }, [work]);

  expect(assigned.chapters).toEqual([{ id: 'c-1', name: 'Capítulo 1', lookup: { sourceId: 'pt.a', mangaId: 'm-a', chapterId: 'c-1' } }]);
  expect(assigned.chapterId).toBe('c-1');
});

it('starts the restore only when the file is sent, and keeps the started session when the upload fails', async () => {
  const started: RestoreOverview = { session: { ...session, step: 'FILE', header: null }, report: null, undoAvailable: false };
  const api = {
    overview: vi.fn(async () => ({ session: null, report: null, undoAvailable: false }) as RestoreOverview),
    start: vi.fn(async () => started),
    upload: vi.fn(async () => {
      throw new Error('offline');
    }),
  };
  const wizard = Injector.create({
    providers: [RestoreWizard, { provide: RestoreApi, useValue: api }, { provide: DOCUMENT, useValue: fakeDocument() }],
  }).get(RestoreWizard);

  await wizard.load();
  expect(api.start).not.toHaveBeenCalled();
  api.overview.mockResolvedValue(started);
  expect(await wizard.begin(false, new Blob(['x']))).toBe(false);
  expect(api.start).toHaveBeenCalledWith(false);
  expect(wizard.session()?.step).toBe('FILE');

  // Sending again only uploads: the session already exists.
  api.upload.mockResolvedValue({} as never);
  expect(await wizard.begin(false, new Blob(['x']))).toBe(true);
  expect(api.start).toHaveBeenCalledTimes(1);
});

it('waits for the server to come back after applying and only then reports the restore', async () => {
  vi.useFakeTimers();

  try {
    const applying: RestoreOverview = { session: { ...session, step: 'APPLYING' }, report: null, undoAvailable: false };
    const back: RestoreOverview = {
      session: { ...session, step: 'REPORT' },
      report: {
        appliedAt: 2,
        sourcesInstalled: [],
        sourcesFailed: [],
        worksRestored: [],
        worksSkipped: [],
        unmatchedProgress: [],
        downloadsLinked: 0,
        downloadsDeleted: 0,
        pending: [],
        undone: false,
        groupsReplaced: ['settings'],
        groupsKept: [],
        removed: {},
        sessionsEnded: 0,
        sourcesUninstalled: [],
        serverDefaultsDiscarded: [],
        personalDefaultsDiscarded: [],
      },
      undoAvailable: true,
    };
    const api = {
      overview: vi.fn(async () => ({ session, report: null, undoAvailable: false }) as RestoreOverview),
      apply: vi.fn(async () => applying),
    };
    const page = fakeDocument();
    const wizard = Injector.create({
      providers: [RestoreWizard, { provide: RestoreApi, useValue: api }, { provide: DOCUMENT, useValue: page }],
    }).get(RestoreWizard);

    await wizard.load();
    expect(await wizard.apply()).toBe(true);
    expect(wizard.restarting()).toBe(true);
    // The server is down for two attempts, then answers with the swapped session.
    api.overview.mockRejectedValueOnce(new Error('down')).mockRejectedValueOnce(new Error('down')).mockResolvedValue(back);
    await vi.advanceTimersByTimeAsync(2000);
    await vi.advanceTimersByTimeAsync(2000);
    expect(wizard.restarted()).toBe(false);
    await vi.advanceTimersByTimeAsync(2000);
    expect(wizard.restarted()).toBe(true);
    expect(wizard.session()?.step).toBe('REPORT');
    // The tab starts the application again, so nothing loaded before the restore stays.
    expect(page.location.replace).toHaveBeenCalledWith('http://localhost/restore?restored=1');
  } finally {
    vi.useRealTimers();
  }
});
