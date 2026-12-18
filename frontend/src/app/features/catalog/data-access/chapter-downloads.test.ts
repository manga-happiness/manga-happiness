import '@angular/compiler';
import { Injector, signal, ɵChangeDetectionScheduler, ɵEffectScheduler } from '@angular/core';
import { describe, expect, it, vi } from 'vitest';
import type { Chapter } from '../../../core/api/catalog.models.js';
import { DownloadsApi } from '../../../core/api/downloads-api.js';
import type { ChapterVerification, Job, JobStatus } from '../../../core/api/downloads.models.js';
import { StorageApi } from '../../../core/api/storage-api.js';
import { RuntimeStatus } from '../../../core/runtime-status/runtime-status.js';
import { ChapterDownloads, chapterDownloadStates, downloadedFromDetails, downloadedFromServer } from './chapter-downloads.js';

const job = (id: string, chapterId: string, status: JobStatus, extra: Partial<Job> = {}): Job => ({
  id,
  sourceId: 'source',
  mangaId: 'manga',
  chapterId,
  mangaTitle: 'Title',
  chapterName: chapterId,
  mangaUrl: null,
  chapterUrl: null,
  coverUrl: null,
  status,
  completedPages: 0,
  sourcePageCount: 0,
  outputFileCount: 0,
  errorCode: null,
  warning: null,
  interventionId: null,
  outputPath: null,
  saveAsCbz: false,
  splitTallImages: false,
  splitTargetHeightPx: 0,
  revision: 1,
  createdAt: 1,
  updatedAt: 1,
  ...extra,
});

const chapter = (id: string, extra: Partial<Chapter> = {}): Chapter => ({
  id,
  sourceId: 'source',
  mangaId: 'manga',
  name: id,
  number: null,
  readingOrder: 0,
  uploadedAt: null,
  url: null,
  ...extra,
});

describe('chapter download states', () => {
  it('take progress from unfinished jobs and downloaded chapters from the work, ignoring other works', () => {
    const downloaded = downloadedFromServer([
      { downloadId: 'd4', chapterId: 'c4', chapterKey: 'k4', listedChapterId: 'c4', previousVersion: false },
      { downloadId: 'd7', chapterId: 'c7', chapterKey: 'k7', listedChapterId: 'c7', previousVersion: false },
      { downloadId: 'd9', chapterId: 'old/c9', chapterKey: 'k9', listedChapterId: 'c9', previousVersion: true },
    ]);
    const states = chapterDownloadStates(
      [
        job('queued', 'c1', 'QUEUED'),
        job('running', 'c2', 'DOWNLOADING', { completedPages: 1, sourcePageCount: 3 }),
        job('processing', 'c3', 'PROCESSING', { completedPages: 3, sourcePageCount: 3 }),
        job('retrying', 'c7', 'QUEUED', { createdAt: 2 }),
        job('elsewhere', 'c8', 'QUEUED', { mangaId: 'other' }),
      ],
      downloaded,
      'source',
      'manga',
    );

    expect(Object.fromEntries(states)).toEqual({
      c1: { kind: 'active', percent: null, jobId: 'queued' },
      c2: { kind: 'active', percent: 33, jobId: 'running' },
      c3: { kind: 'active', percent: 100, jobId: 'processing' },
      c4: { kind: 'downloaded', downloadId: 'd4', previousVersion: false },
      c7: { kind: 'active', percent: null, jobId: 'retrying' },
      c9: { kind: 'downloaded', downloadId: 'd9', previousVersion: true },
    });
  });

  it('start from the downloaded state of the details until the work answers', () => {
    const downloaded = downloadedFromDetails([
      chapter('c1', { downloaded: true, downloadId: 'd1' }),
      chapter('c2', { downloaded: true, downloadedPreviousVersion: true, downloadId: 'd2' }),
      chapter('c3', {
        variants: [{ id: 'c3v2', name: 'c3v2', number: null, sourceId: 'source', mangaId: 'manga', downloaded: true }],
      }),
      chapter('c4'),
    ]);

    expect(Object.fromEntries(downloaded)).toEqual({
      c1: { downloadId: 'd1', previousVersion: false },
      c2: { downloadId: 'd2', previousVersion: true },
      c3v2: { downloadId: null, previousVersion: false },
    });
  });
});

describe('the SHA-256 check of a downloaded chapter', () => {
  it('runs one check at a time and publishes a failure instead of a result', async () => {
    let finish!: (value: ChapterVerification) => void;
    const verifyDownloadedChapter = vi.fn(() => new Promise<ChapterVerification>((resolve) => (finish = resolve)));
    const injector = Injector.create({
      providers: [
        { provide: ɵEffectScheduler, useFactory: () => ɵEffectScheduler.ɵprov.factory() },
        { provide: ɵChangeDetectionScheduler, useValue: { notify: vi.fn() } },
        {
          provide: RuntimeStatus,
          useValue: { snapshot: signal({ cursor: 0, jobs: [], sessions: [], interventions: [] }), chapterStatusRevision: signal(0) },
        },
        { provide: StorageApi, useValue: {} },
        { provide: DownloadsApi, useValue: { verifyDownloadedChapter } },
        ChapterDownloads,
      ],
    });

    try {
      const downloads = injector.get(ChapterDownloads);
      const mismatch: ChapterVerification = { status: 'MISMATCH', pageCount: 3, mismatchedPages: [2], metadataMismatch: false };
      const running = downloads.verify('d1');

      expect(downloads.verifying()).toBe('d1');
      expect(await downloads.verify('d2')).toBeNull();
      expect(verifyDownloadedChapter).toHaveBeenCalledTimes(1);
      finish(mismatch);
      expect(await running).toEqual(mismatch);
      expect(downloads.verifying()).toBeNull();
      expect(downloads.error()).toBe('');

      verifyDownloadedChapter.mockRejectedValueOnce(new Error('offline'));
      expect(await downloads.verify('d1')).toBeNull();
      expect(downloads.error()).not.toBe('');
      expect(downloads.verifying()).toBeNull();
    } finally {
      injector.destroy();
    }
  });
});
