import '@angular/compiler';
import { describe, expect, it } from 'vitest';
import type { Chapter } from '../../../core/api/catalog.models.js';
import type { Job, JobStatus } from '../../../core/api/downloads.models.js';
import { chapterDownloadStates, downloadedFromDetails, downloadedFromServer } from './chapter-downloads.js';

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
