import { DestroyRef, Injectable, effect, inject, signal, untracked } from '@angular/core';
import { DownloadsApi } from '../../../core/api/downloads-api.js';
import { errorMessage } from '../../../core/api/api-errors.js';
import type { Chapter } from '../../../core/api/catalog.models.js';
import type { ChapterVerification, DownloadedChapter, Job } from '../../../core/api/downloads.models.js';
import { jobTerminal } from '../../../core/api/downloads.models.js';
import { StorageApi } from '../../../core/api/storage-api.js';
import { RuntimeStatus } from '../../../core/runtime-status/runtime-status.js';

/**
 * Download state of one chapter: queued or running (with page progress once the page count is
 * known), downloaded (its downloaded chapter, which may hold a previous version), or neither.
 */
export type ChapterDownloadState =
  { kind: 'active'; percent: number | null; jobId: string } | { kind: 'downloaded'; downloadId: string | null; previousVersion: boolean };

/** The downloaded chapter a listed chapter reads, by the id of that chapter. */
export type DownloadedByChapter = ReadonlyMap<string, { downloadId: string | null; previousVersion: boolean }>;

const percent = (job: Job) =>
  job.status === 'PROCESSING'
    ? 100
    : job.sourcePageCount > 0
      ? Math.min(100, Math.round((job.completedPages / job.sourcePageCount) * 100))
      : null;

/** The downloaded state the work's details carry: each row and each variant that has a downloaded chapter. */
export function downloadedFromDetails(chapters: readonly Chapter[]): DownloadedByChapter {
  const downloaded = new Map<string, { downloadId: string | null; previousVersion: boolean }>();

  for (const chapter of chapters) {
    if (chapter.downloaded) {
      downloaded.set(chapter.id, { downloadId: chapter.downloadId ?? null, previousVersion: !!chapter.downloadedPreviousVersion });
    }

    for (const variant of chapter.variants ?? []) {
      if (variant.downloaded && !downloaded.has(variant.id)) {
        downloaded.set(variant.id, { downloadId: null, previousVersion: false });
      }
    }
  }

  return downloaded;
}

/** The downloaded chapters of a work by the listed chapter each is read for. */
export function downloadedFromServer(chapters: readonly DownloadedChapter[]): DownloadedByChapter {
  return new Map(
    chapters.map((chapter) => [chapter.listedChapterId, { downloadId: chapter.downloadId, previousVersion: chapter.previousVersion }]),
  );
}

/**
 * Chapter states of one manga: an unfinished job of the snapshot wins over a downloaded chapter, so
 * a chapter being downloaded again shows its progress.
 */
export function chapterDownloadStates(
  jobs: readonly Job[],
  downloaded: DownloadedByChapter,
  sourceId: string,
  mangaId: string,
): ReadonlyMap<string, ChapterDownloadState> {
  const states = new Map<string, ChapterDownloadState>();

  for (const [chapterId, chapter] of downloaded) {
    states.set(chapterId, { kind: 'downloaded', downloadId: chapter.downloadId, previousVersion: chapter.previousVersion });
  }

  for (const job of jobs) {
    if (job.sourceId === sourceId && job.mangaId === mangaId && !jobTerminal(job.status)) {
      states.set(job.chapterId, { kind: 'active', percent: percent(job), jobId: job.id });
    }
  }

  return states;
}

/** The unfinished jobs of the snapshot that belong to a work, by id. */
function workJobs(jobs: readonly Job[], sourceId: string, mangaId: string): Set<string> {
  return new Set(jobs.filter((job) => job.sourceId === sourceId && job.mangaId === mangaId).map((job) => job.id));
}

/**
 * Per-chapter download state of the details screen. Unfinished downloads come from the application
 * SSE snapshot; downloaded chapters from the work's details, refreshed through the downloaded
 * chapters of the work (local data only, never the source) when a job of the work leaves the
 * snapshot or a downloaded chapter is deleted. One cancellation and one deletion run at a time;
 * nothing is published after the owner is destroyed, nor for a work the screen no longer shows.
 */
@Injectable()
export class ChapterDownloads {
  private readonly runtime = inject(RuntimeStatus);
  private readonly api = inject(StorageApi);
  private readonly downloadsApi = inject(DownloadsApi);
  private readonly removingState = signal<string | null>(null);
  private readonly cancellingState = signal<string | null>(null);
  private readonly verifyingState = signal<string | null>(null);
  private readonly errorState = signal('');
  private readonly workState = signal<{ sourceId: string; mangaId: string } | null>(null);
  private readonly downloadedState = signal<DownloadedByChapter>(new Map());
  readonly downloaded = this.downloadedState.asReadonly();
  private destroyed = false;
  private visit = 0;
  private seen = new Set<string>();

  /** Downloaded chapter whose files are being deleted. */
  readonly removing = this.removingState.asReadonly();
  /** Job whose download is being cancelled. */
  readonly cancelling = this.cancellingState.asReadonly();
  /** Downloaded chapter whose files are being checked against their SHA-256. */
  readonly verifying = this.verifyingState.asReadonly();
  /** Translation key of the last deletion failure. */
  readonly error = this.errorState.asReadonly();

  constructor() {
    effect(() => {
      this.runtime.chapterStatusRevision();

      if (this.workState()) untracked(() => void this.reload());
    });
    inject(DestroyRef).onDestroy(() => {
      this.destroyed = true;
      this.visit++;
    });
    effect(() => {
      const work = this.workState();
      const current = work ? workJobs(this.runtime.snapshot().jobs, work.sourceId, work.mangaId) : new Set<string>();
      const left = [...this.seen].some((id) => !current.has(id));

      this.seen = current;

      if (left) {
        untracked(() => void this.reload());
      }
    });
  }

  /**
   * Follows [chapters] of the work [sourceId]/[mangaId], as its details describe them, then asks for
   * its downloaded chapters, which also name the ones the details only flag.
   */
  follow(sourceId: string, mangaId: string, chapters: readonly Chapter[]) {
    const current = this.workState();

    if (current?.sourceId !== sourceId || current.mangaId !== mangaId) {
      this.workState.set({ sourceId, mangaId });
      this.seen = new Set();
    }

    this.downloadedState.set(downloadedFromDetails(chapters));
    void this.reload();
  }

  /** Reads the live snapshot, so a computed caller follows SSE updates. */
  states(sourceId: string, mangaId: string) {
    return chapterDownloadStates(this.runtime.snapshot().jobs, this.downloadedState(), sourceId, mangaId);
  }

  /** Asks the server again which chapters of the work have a downloaded chapter. */
  async reload() {
    const work = this.workState();

    if (!work) {
      return;
    }

    const visit = ++this.visit;

    try {
      const downloaded = await this.downloadsApi.downloadedChapters(work.sourceId, work.mangaId);

      if (!this.destroyed && visit === this.visit) {
        this.downloadedState.set(downloadedFromServer(downloaded));
      }
    } catch {
      // The details keep the state they had; the next change asks again.
    }
  }

  /** Deletes the files of a downloaded chapter; resolves true on success. */
  async remove(downloadId: string) {
    if (this.removingState()) {
      return false;
    }

    this.removingState.set(downloadId);
    this.errorState.set('');

    try {
      await this.api.deleteChapter(downloadId);

      if (!this.destroyed) {
        await this.reload();
      }

      return true;
    } catch (error) {
      if (!this.destroyed) {
        this.errorState.set(errorMessage(error));
      }

      return false;
    } finally {
      if (!this.destroyed) {
        this.removingState.set(null);
      }
    }
  }

  /**
   * Checks every file of a downloaded chapter against its manifest's SHA-256, one check at a time;
   * resolves its result, or null when it could not run (the failure is published in [error]).
   */
  async verify(downloadId: string): Promise<ChapterVerification | null> {
    if (this.verifyingState()) {
      return null;
    }

    this.verifyingState.set(downloadId);
    this.errorState.set('');

    try {
      const result = await this.downloadsApi.verifyDownloadedChapter(downloadId);

      return this.destroyed ? null : result;
    } catch (error) {
      if (!this.destroyed) {
        this.errorState.set(errorMessage(error));
      }

      return null;
    } finally {
      if (!this.destroyed) {
        this.verifyingState.set(null);
      }
    }
  }

  /** Cancels the job's unfinished download; resolves true on success. The job stays in the history. */
  async cancel(jobId: string) {
    if (this.cancellingState()) {
      return false;
    }

    this.cancellingState.set(jobId);
    this.errorState.set('');

    try {
      await this.downloadsApi.action(jobId, 'cancel');

      if (!this.destroyed) {
        await this.runtime.refresh();
      }

      return true;
    } catch (error) {
      if (!this.destroyed) {
        this.errorState.set(errorMessage(error));
      }

      return false;
    } finally {
      if (!this.destroyed) {
        this.cancellingState.set(null);
      }
    }
  }

  clearError() {
    this.errorState.set('');
  }
}
