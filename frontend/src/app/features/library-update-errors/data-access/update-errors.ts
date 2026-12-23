import { DestroyRef, Injectable, computed, inject, signal } from '@angular/core';
import { errorMessage } from '../../../core/api/api-errors.js';
import type { ChapterStatus } from '../../../core/api/chapter-status.models.js';
import { checkFailure, type CheckFailure } from '../../../core/api/check-reasons.js';
import { LibraryUpdateErrorsApi } from '../../../core/api/library-update-errors-api.js';
import type { UpdateError, UpdateErrorsFilter, UpdateErrorsPage } from '../../../core/api/library-update-errors.models.js';

const PAGE_SIZE = 50;

/** The works loaded so far that failed for one reason, and how many there are in all. */
export interface UpdateErrorSection {
  readonly key: string;
  readonly failure: CheckFailure;
  readonly count: number;
  readonly items: readonly UpdateError[];
}

/** A result to announce: a translation key and how many works it is about. */
export interface UpdateErrorsNotice {
  readonly message: string;
  readonly count: number;
}

const reasonOf = (value: { code: string; httpStatus: number | null }) => `${value.code}:${value.httpStatus ?? ''}`;

/**
 * The page of library works with a failed chapter check. A change the event stream reports reads
 * again as many works as were loaded and replaces them at once, so rows disappear in place; changes
 * that arrive during that read ask for one more. An answer for older filters is dropped.
 */
@Injectable()
export class UpdateErrorsState {
  private readonly api = inject(LibraryUpdateErrorsApi);
  private readonly pageState = signal<UpdateErrorsPage | null>(null);
  private readonly itemsState = signal<readonly UpdateError[]>([]);
  private readonly statusState = signal<readonly ChapterStatus[]>([]);
  private readonly nsfwState = signal(true);
  private readonly loadingState = signal(false);
  private readonly busyState = signal('');
  private readonly loadErrorState = signal('');
  private readonly actionErrorState = signal('');
  private readonly noticeState = signal<UpdateErrorsNotice | null>(null);
  private reads = new AbortController();
  private visit = 0;
  private stale = false;
  private destroyed = false;

  readonly statuses = this.statusState.asReadonly();
  readonly hideNsfw = this.nsfwState.asReadonly();
  readonly loading = this.loadingState.asReadonly();
  /** `all`, `clear` or the work being checked again; empty when idle. */
  readonly busy = this.busyState.asReadonly();
  readonly loadError = this.loadErrorState.asReadonly();
  readonly actionError = this.actionErrorState.asReadonly();
  readonly notice = this.noticeState.asReadonly();
  readonly loaded = computed(() => this.pageState() !== null);
  readonly total = computed(() => this.pageState()?.total ?? 0);
  readonly hiddenNsfw = computed(() => this.pageState()?.hiddenNsfw ?? 0);
  readonly running = computed(() => this.pageState()?.running ?? false);
  readonly hasMore = computed(() => (this.pageState()?.next ?? null) !== null);
  readonly filtered = computed(() => this.statusState().length > 0 || this.hiddenNsfw() > 0);
  /** Whether some listed work can be checked; the ones not loaded yet may be. */
  readonly retryable = computed(() => this.hasMore() || this.itemsState().some((item) => item.retryable));
  readonly sections = computed<UpdateErrorSection[]>(() => {
    const items = this.itemsState();

    return (this.pageState()?.groups ?? [])
      .map((group) => ({
        key: reasonOf(group),
        failure: checkFailure(group.code, group.httpStatus),
        count: group.count,
        items: items.filter((item) => reasonOf(item) === reasonOf(group)),
      }))
      .filter((section) => section.items.length > 0);
  });

  constructor() {
    inject(DestroyRef).onDestroy(() => {
      this.destroyed = true;
      this.visit++;
      this.reads.abort();
    });
  }

  chooseStatuses(statuses: readonly ChapterStatus[]) {
    this.statusState.set(statuses);

    return this.restart();
  }

  chooseHideNsfw(hide: boolean) {
    this.nsfwState.set(hide);

    return this.restart();
  }

  /** Reads the list from its first page and forgets the works in view. */
  restart(): Promise<void> {
    this.reads.abort();
    this.reads = new AbortController();
    this.visit++;
    this.stale = false;
    this.loadingState.set(false);
    this.pageState.set(null);
    this.itemsState.set([]);

    return this.refresh();
  }

  /** Reads again the works in view, keeping them on screen until the answer arrives. */
  async refresh(): Promise<void> {
    if (this.loadingState()) {
      this.stale = true;

      return;
    }

    const visit = this.visit;

    do {
      this.stale = false;
      await this.read(visit, null, Math.max(PAGE_SIZE, this.itemsState().length));
    } while (this.stale && visit === this.visit && !this.loadErrorState());
  }

  /** Loads the next page, unless one is loading or the list ended. */
  async more(): Promise<void> {
    const next = this.pageState()?.next ?? null;

    if (next === null || this.loadingState()) {
      return;
    }

    const visit = this.visit;

    await this.read(visit, next, PAGE_SIZE);

    if (this.stale && visit === this.visit) {
      await this.refresh();
    }
  }

  retryAll() {
    return this.act('all', async () => {
      const run = await this.api.retryAll(this.filter());

      return { message: 'updateErrors.retryStarted', count: run.counts.total };
    });
  }

  retry(libraryId: string) {
    return this.act(libraryId, async () => {
      const run = await this.api.retry(libraryId);

      return { message: 'updateErrors.retryStarted', count: run.counts.total };
    });
  }

  /** Forgets the listed failures. [asOf] is what the list knew when the person was asked about it. */
  clear(asOf: number) {
    return this.act('clear', async () => {
      const { cleared } = await this.api.clear(this.filter(), asOf);

      return { message: 'updateErrors.cleared', count: cleared };
    });
  }

  /** When the newest failure of the list in view happened. */
  asOf(): number {
    return this.pageState()?.asOf ?? 0;
  }

  private filter(): UpdateErrorsFilter {
    return { statuses: this.statusState(), hideNsfw: this.nsfwState() };
  }

  /** Reads [wanted] works after [cursor], page by page, and shows them together. */
  private async read(visit: number, cursor: string | null, wanted: number) {
    this.loadingState.set(true);
    this.loadErrorState.set('');

    try {
      const kept = cursor === null ? [] : this.itemsState();
      const items: UpdateError[] = [];
      let next = cursor;
      let page: UpdateErrorsPage;

      do {
        page = await this.api.page(this.filter(), next, PAGE_SIZE, this.reads.signal);

        if (visit !== this.visit) {
          return;
        }

        items.push(...page.items);
        next = page.next;
      } while (next !== null && items.length < wanted);

      // A work that failed again between two pages moves to another reason and could come twice.
      const latest = new Map([...kept, ...items].map((item) => [item.libraryId, item]));

      this.itemsState.set([...latest.values()]);
      this.pageState.set(page);
    } catch (error) {
      if (visit === this.visit) {
        this.loadErrorState.set(errorMessage(error));
      }
    } finally {
      if (visit === this.visit) {
        this.loadingState.set(false);
      }
    }
  }

  private async act(operation: string, action: () => Promise<UpdateErrorsNotice>) {
    if (this.busyState()) {
      return;
    }

    this.busyState.set(operation);
    this.actionErrorState.set('');
    this.noticeState.set(null);

    try {
      const notice = await action();

      if (!this.destroyed) {
        this.noticeState.set(notice);
      }
    } catch (error) {
      if (!this.destroyed) {
        this.actionErrorState.set(errorMessage(error));
      }
    } finally {
      this.busyState.set('');
    }

    if (!this.destroyed) {
      await this.refresh();
    }
  }
}
