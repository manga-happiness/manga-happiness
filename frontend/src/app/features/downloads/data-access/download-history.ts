import { DestroyRef, Injectable, computed, effect, inject, signal, untracked } from '@angular/core';
import { DownloadsApi } from '../../../core/api/downloads-api.js';
import { errorMessage } from '../../../core/api/api-errors.js';
import type { ChapterStatus } from '../../../core/api/chapter-status.models.js';
import type { Job, JobAction, JobHistory, JobOrigin } from '../../../core/api/downloads.models.js';
import { jobTerminal } from '../../../core/api/downloads.models.js';
import { NsfwPreference } from '../../../core/library/nsfw-preference.js';
import { RuntimeStatus } from '../../../core/runtime-status/runtime-status.js';

/** The page sizes of the history; the first is the default. */
export const HISTORY_PAGE_SIZES = [20, 50, 100] as const;

/** The origin filter a select value stands for; anything unknown shows every job. */
export function originChoice(value: string, origins: readonly JobOrigin[]): JobOrigin | 'ALL' {
  return (origins as readonly string[]).includes(value) ? (value as JobOrigin) : 'ALL';
}

/**
 * The jobs of a history page with the live state of the unfinished ones: a job the snapshot has is
 * shown as the snapshot has it, so its progress moves between two reloads of the page.
 */
export function withLiveJobs(page: readonly Job[], live: readonly Job[]): readonly Job[] {
  const byId = new Map(live.map((job) => [job.id, job]));

  return page.map((job) => byId.get(job.id) ?? job);
}

/** Whether [job] may be downloaded again: it failed or was cancelled and nothing unfinished downloads its chapter. */
export function canRedo(job: Job, live: readonly Job[]): boolean {
  return (
    (job.status === 'FAILED' || job.status === 'CANCELLED') &&
    !live.some(
      (other) =>
        other.id !== job.id &&
        !jobTerminal(other.status) &&
        other.sourceId === job.sourceId &&
        other.mangaId === job.mangaId &&
        other.chapterId === job.chapterId,
    )
  );
}

/** The page to show once the history has [total] jobs: the requested one, or the last that still has jobs. */
export function pageInRange(page: number, size: number, total: number): number {
  return Math.min(Math.max(1, page), Math.max(1, Math.ceil(total / size)));
}

/**
 * The server-ordered download queue and history. The page in view is loaded
 * again whenever the queue changes (each SSE snapshot carries a new cursor) or its criteria change;
 * an answer older than the latest request is dropped. Actions report their failure as a translation key.
 */
@Injectable()
export class DownloadHistory {
  private readonly api = inject(DownloadsApi);
  private readonly runtime = inject(RuntimeStatus);
  private readonly historyState = signal<JobHistory | null>(null);
  private readonly pageState = signal(1);
  private readonly sizeState = signal<number>(HISTORY_PAGE_SIZES[0]);
  private readonly originState = signal<JobOrigin | 'ALL'>('ALL');
  private readonly statusState = signal<readonly ChapterStatus[]>([]);
  /** Null until the user's NSFW preference loads, so the first page already follows it. */
  private readonly nsfwState = signal<boolean | null>(null);
  private readonly loadingState = signal(false);
  private readonly busyState = signal('');
  private readonly errorState = signal('');
  private visit = 0;
  /** The cursor and criteria the page in view was last requested for. */
  private requested = '';
  private loading: AbortController | null = null;
  private destroyed = false;

  readonly history = this.historyState.asReadonly();
  readonly page = this.pageState.asReadonly();
  readonly size = this.sizeState.asReadonly();
  readonly origin = this.originState.asReadonly();
  readonly statuses = this.statusState.asReadonly();
  readonly hideNsfw = computed(() => this.nsfwState() ?? true);
  readonly pending = this.loadingState.asReadonly();
  /** The job being changed, or the current bulk operation. */
  readonly busy = this.busyState.asReadonly();
  /** Translation key of the last failure. */
  readonly error = this.errorState.asReadonly();
  /** The jobs of the page in view, unfinished ones with their live progress. */
  readonly jobs = computed(() => withLiveJobs(this.historyState()?.jobs ?? [], this.runtime.snapshot().jobs));

  constructor() {
    inject(DestroyRef).onDestroy(() => {
      this.destroyed = true;
      this.loading?.abort();
    });
    void inject(NsfwPreference)
      .load()
      .then((hide) => {
        if (!this.destroyed && this.nsfwState() === null) this.nsfwState.set(hide);
      });
    effect(() => {
      // The cursor moves with every queue change; the criteria with the user's choices.
      const statuses = this.statusState();
      const hideNsfw = this.nsfwState();

      if (hideNsfw === null) return;

      const revision = statuses.length ? this.runtime.chapterStatusRevision() : 0;
      const criteria = JSON.stringify([
        this.runtime.snapshot().cursor,
        revision,
        this.pageState(),
        this.sizeState(),
        this.originState(),
        statuses,
        hideNsfw,
      ]);

      if (criteria !== this.requested) {
        this.requested = criteria;
        untracked(() => void this.load());
      }
    });
  }

  chooseOrigin(origin: JobOrigin | 'ALL') {
    this.originState.set(origin);
    this.pageState.set(1);
  }

  choosePage(page: number, size: number) {
    if ((HISTORY_PAGE_SIZES as readonly number[]).includes(size)) {
      this.sizeState.set(size);
    }

    this.pageState.set(Math.max(1, page));
  }

  chooseHideNsfw(hide: boolean) {
    this.nsfwState.set(hide);
    this.pageState.set(1);
    this.historyState.set(null);
  }

  chooseStatuses(statuses: readonly ChapterStatus[]) {
    this.statusState.set(statuses);
    this.pageState.set(1);
    this.historyState.set(null);
  }

  /** Loads the page in view; a page past the end moves back to the last one with jobs. */
  async load() {
    const visit = ++this.visit;

    this.loading?.abort();
    const controller = new AbortController();

    this.loading = controller;
    this.loadingState.set(true);

    try {
      const origin = this.originState();
      const history = await this.api.history(
        this.pageState(),
        this.sizeState(),
        origin === 'ALL' ? null : origin,
        controller.signal,
        this.statusState(),
        this.hideNsfw(),
      );

      if (this.destroyed || visit !== this.visit) {
        return;
      }

      const page = pageInRange(this.pageState(), this.sizeState(), history.total);

      if (page !== this.pageState()) {
        this.pageState.set(page);

        return;
      }

      this.historyState.set(history);
    } catch (error) {
      if (!this.destroyed && visit === this.visit && !controller.signal.aborted) {
        this.errorState.set(errorMessage(error));
      }
    } finally {
      if (!this.destroyed && visit === this.visit) this.loadingState.set(false);
    }
  }

  async action(job: Job, action: JobAction) {
    await this.run(job.id, async () => {
      await this.api.action(job.id, action);
    });
  }

  async actionAll(action: 'pause' | 'resume' | 'cancel') {
    await this.run('queue', async () => {
      await this.api.actionAll(action);
    });
  }

  /** Deletes a finished job from the history, without a confirmation; its downloaded chapter stays. */
  async remove(job: Job) {
    await this.run(job.id, async () => {
      await this.api.remove(job.id);
    });
  }

  /** Deletes every finished job; the caller confirms first. */
  async clear() {
    await this.run('history', async () => {
      await this.api.clearHistory();
    });
  }

  clearError() {
    this.errorState.set('');
  }

  private async run(busy: string, work: () => Promise<void>) {
    if (this.busyState()) {
      return;
    }

    this.busyState.set(busy);
    this.errorState.set('');

    try {
      await work();

      if (!this.destroyed) {
        await this.runtime.refresh();
        await this.load();
      }
    } catch (error) {
      if (!this.destroyed) {
        this.errorState.set(errorMessage(error));
      }
    } finally {
      if (!this.destroyed) {
        this.busyState.set('');
      }
    }
  }
}
