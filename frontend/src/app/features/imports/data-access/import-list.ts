import { HttpErrorResponse } from '@angular/common/http';
import { DestroyRef, Injectable, computed, inject, signal } from '@angular/core';
import { ChapterImportApi } from '../../../core/api/chapter-import-api.js';
import type { ImportBatch, ImportDrafts, ImportHistory, ImportQueueAction } from '../../../core/api/chapter-import.models.js';
import { IMPORT_HISTORY_SIZES } from '../../../core/api/chapter-import.models.js';
import { RuntimeStatus } from '../../../core/runtime-status/runtime-status.js';
import { importError, type ImportMessage } from './chapter-import-session.js';

/** Where a move puts an import: right after [after], or at the start of the queue when it is null. */
export interface QueueMove {
  id: string;
  after: string | null;
}

/**
 * Where an import goes when the queue as shown ([order], the one being applied first) has it moved
 * from [from] to [to]: never before the import being applied, which itself never moves. Null when
 * nothing would change.
 */
export function queueMove(order: readonly ImportBatch[], from: number, to: number): QueueMove | null {
  const moved = order[from];

  if (!moved || moved.running || from === to) {
    return null;
  }

  const pinned = order.filter((batch) => batch.running).length;
  const rest = order.filter((batch) => batch !== moved);
  const index = Math.max(pinned, Math.min(to, rest.length));

  rest.splice(index, 0, moved);

  if (rest.every((batch, position) => batch === order[position])) {
    return null;
  }

  const before = rest[index - 1];

  return { id: moved.id, after: before && !before.running ? before.id : null };
}

/** [order] with the import [move] names placed as the server will place it. */
export function applyMove(order: readonly ImportBatch[], move: QueueMove): ImportBatch[] {
  const moved = order.find((batch) => batch.id === move.id);

  if (!moved) {
    return [...order];
  }

  const rest = order.filter((batch) => batch !== moved);
  const index = move.after === null ? rest.filter((batch) => batch.running).length : rest.findIndex((batch) => batch.id === move.after) + 1;

  rest.splice(index, 0, moved);

  return rest;
}

const conflict = (error: unknown) =>
  error instanceof HttpErrorResponse &&
  !!error.error &&
  typeof error.error === 'object' &&
  (error.error as { code?: unknown }).code === 'IMPORT_QUEUE_CHANGED';

/**
 * The list of chapter imports: the server queue in the order it applies them, one page of the
 * history and the caller's drafts with the space they take. Every list is read again whenever the
 * event stream says the imports changed, so a pause or a move by another curator shows at once.
 * Each read is guarded by its own token, so a late answer never replaces a newer one.
 */
@Injectable()
export class ImportList {
  private readonly api = inject(ChapterImportApi);

  private readonly queueState = signal<readonly ImportBatch[]>([]);
  private readonly historyState = signal<ImportHistory | null>(null);
  private readonly draftsState = signal<ImportDrafts | null>(null);
  private readonly pageState = signal(1);
  private readonly sizeState = signal<number>(IMPORT_HISTORY_SIZES[0]);
  private readonly loadedState = signal(false);
  private readonly busyState = signal(false);
  private readonly errorState = signal<ImportMessage | null>(null);
  private readonly noticeState = signal<string | null>(null);

  readonly queue = this.queueState.asReadonly();
  readonly history = this.historyState.asReadonly();
  readonly drafts = this.draftsState.asReadonly();
  readonly page = this.pageState.asReadonly();
  readonly size = this.sizeState.asReadonly();
  readonly loaded = this.loadedState.asReadonly();
  readonly busy = this.busyState.asReadonly();
  readonly error = this.errorState.asReadonly();
  /** Translation key of a notice about a change another user made first. */
  readonly notice = this.noticeState.asReadonly();
  readonly canPauseAll = computed(() => this.queueState().some((batch) => batch.state === 'QUEUED' || batch.state === 'APPLYING'));
  readonly canResumeAll = computed(() => this.queueState().some((batch) => batch.state === 'PAUSED'));
  readonly canCancelAll = computed(() => this.queueState().length > 0);

  private readonly tokens = { queue: 0, history: 0, drafts: 0 };
  private readonly reads = new AbortController();
  private destroyed = false;

  constructor() {
    const stop = inject(RuntimeStatus).onImportsChange(() => void this.reload());

    inject(DestroyRef).onDestroy(() => {
      stop();
      this.destroyed = true;
      this.reads.abort();
    });
  }

  /** Reads the three lists again. */
  async reload() {
    await Promise.all([this.loadQueue(), this.loadHistory(), this.loadDrafts()]);
    this.loadedState.set(true);
  }

  choosePage(page: number, size: number) {
    this.pageState.set(size === this.sizeState() ? page : 1);
    this.sizeState.set(size);
    void this.loadHistory();
  }

  pause(id: string) {
    return this.act(() => this.api.pause(id));
  }

  resume(id: string) {
    return this.act(() => this.api.resume(id));
  }

  cancel(id: string) {
    return this.act(() => this.api.cancel(id));
  }

  changeAll(action: ImportQueueAction) {
    return this.act(() => this.api.changeAll(action));
  }

  retry(id: string) {
    return this.act(() => this.api.retry(id));
  }

  remove(id: string) {
    return this.act(() => this.api.remove(id));
  }

  clearHistory() {
    return this.act(() => this.api.clearHistory());
  }

  discard(id: string) {
    return this.act(() => this.api.discard(id));
  }

  /**
   * Moves an import of the queue at once on the screen, then on the server; when another user moved
   * the queue first, the queue is read again with a notice.
   */
  async move(move: QueueMove) {
    this.queueState.update((order) => applyMove(order, move));
    this.noticeState.set(null);
    await this.act(() => this.api.move(move.id, move.after));
  }

  /** Runs an action; whatever it did, the lists are read again. */
  private async act(action: () => Promise<unknown>) {
    this.busyState.set(true);
    this.errorState.set(null);

    try {
      await action();
    } catch (error) {
      if (!this.destroyed) {
        if (conflict(error)) {
          this.noticeState.set('imports.list.queueChanged');
        } else {
          this.errorState.set(importError(error));
        }
      }
    } finally {
      if (!this.destroyed) {
        this.busyState.set(false);
        await this.reload();
      }
    }
  }

  private async loadQueue() {
    const token = ++this.tokens.queue;

    try {
      const queue = await this.api.queue(this.reads.signal);

      if (token === this.tokens.queue && !this.destroyed) {
        this.queueState.set(queue);
      }
    } catch (error) {
      this.failed(error);
    }
  }

  private async loadHistory() {
    const token = ++this.tokens.history;

    try {
      const history = await this.api.history(this.pageState(), this.sizeState(), this.reads.signal);

      if (token !== this.tokens.history || this.destroyed) {
        return;
      }

      // A page emptied by removals moves back to the last page that still has imports.
      const last = Math.max(1, Math.ceil(history.total / this.sizeState()));

      if (this.pageState() > last) {
        this.pageState.set(last);
        await this.loadHistory();

        return;
      }

      this.historyState.set(history);
    } catch (error) {
      this.failed(error);
    }
  }

  private async loadDrafts() {
    const token = ++this.tokens.drafts;

    try {
      const drafts = await this.api.drafts(this.reads.signal);

      if (token === this.tokens.drafts && !this.destroyed) {
        this.draftsState.set(drafts);
      }
    } catch (error) {
      this.failed(error);
    }
  }

  private failed(error: unknown) {
    if (!this.destroyed && !(error instanceof DOMException && error.name === 'AbortError')) {
      this.errorState.set(importError(error));
    }
  }
}
