import { DestroyRef, Injectable, computed, inject, signal } from '@angular/core';
import { errorMessage } from '../../../core/api/api-errors.js';
import { LogsApi } from '../../../core/api/logs-api.js';
import type { LogContextFilter, LogFilter, LogGap, LogLevel, LogOrigin, LogPage, LogRecord } from '../../../core/api/logs.models.js';
import { RuntimeStatus } from '../../../core/runtime-status/runtime-status.js';

/** Most records the screen keeps; older ones leave from the far end. */
export const MAX_RECORDS = 2000;
/** Records fetched per request. */
export const PAGE_SIZE = 200;
/** Delay before a typed text or tag filter is applied. */
export const FILTER_DEBOUNCE_MS = 300;

export type LogsState = 'loading' | 'live' | 'paused' | 'disconnected' | 'failure';
export type LogsOrder = 'asc' | 'desc';

const emptyFilter = (): LogFilter => ({ levels: [], text: '', origins: [], context: [], tags: '' });

/**
 * The log screen of one tab. It reads the server buffer through the API only: the event stream
 * brings just a revision, and each tab fetches from its own cursor while the screen is open and
 * not paused. Filters run on the server; changing them reloads under a new visit token, so late
 * answers of an older visit are dropped. Clearing hides what is on screen up to the current
 * cursor, in this tab only, until the screen is left.
 */
@Injectable()
export class LogsFacade {
  private readonly api = inject(LogsApi);
  private readonly runtime = inject(RuntimeStatus);
  private readonly recordsState = signal<LogRecord[]>([]);
  private readonly stateState = signal<LogsState>('loading');
  private readonly filterState = signal<LogFilter>(emptyFilter());
  private readonly orderState = signal<LogsOrder>('desc');
  private readonly errorState = signal('');
  private readonly gapState = signal<LogGap | null>(null);
  private readonly hasOlderState = signal(false);
  private readonly olderLoadingState = signal(false);
  private readonly markState = signal<string | null>(null);
  private cursor: string | null = null;
  private olderCursor: string | null = null;
  private visit = 0;
  private fetching: Promise<void> | null = null;
  private pending = false;
  private paused = false;
  private debounce: ReturnType<typeof setTimeout> | undefined;
  private controller = new AbortController();

  /** Records in arrival order, at most [MAX_RECORDS]. */
  readonly records = this.recordsState.asReadonly();
  /** Records in the chosen display order. */
  readonly ordered = computed(() => (this.orderState() === 'desc' ? [...this.recordsState()].reverse() : this.recordsState()));
  readonly state = this.stateState.asReadonly();
  readonly filter = this.filterState.asReadonly();
  readonly order = this.orderState.asReadonly();
  /** Translation key of the last failure. */
  readonly error = this.errorState.asReadonly();
  /** The last gap the server reported, shown until the next reload. */
  readonly gap = this.gapState.asReadonly();
  readonly hasOlder = this.hasOlderState.asReadonly();
  readonly olderLoading = this.olderLoadingState.asReadonly();
  /** Whether the view was cleared; the mark is kept in this tab only. */
  readonly cleared = computed(() => this.markState() !== null);
  /** The export address with the current filters and the clearing mark. */
  readonly exportUrl = computed(() => this.api.exportUrl(this.filterState(), this.markState()));

  constructor() {
    // Each log notice only says the buffer changed; this tab fetches from its own cursor.
    const stop = this.runtime.onLogsChange(() => this.follow());

    inject(DestroyRef).onDestroy(() => {
      stop();
      this.close();
    });
  }

  /** Follows the shared events connection: while it is down no notice arrives, so the state says so. */
  connection(disconnected: boolean) {
    if (disconnected && this.stateState() === 'live') {
      this.stateState.set('disconnected');
    } else if (!disconnected && this.stateState() === 'disconnected') {
      this.stateState.set('live');
      this.follow();
    }
  }

  /** Loads the newest records with the current filters. */
  reload(): Promise<void> {
    clearTimeout(this.debounce);
    this.controller.abort();
    this.controller = new AbortController();
    const visit = ++this.visit;

    this.fetching = null;
    this.pending = false;
    this.cursor = null;
    this.olderCursor = null;
    this.gapState.set(null);
    this.errorState.set('');
    this.stateState.set('loading');

    return this.load(visit);
  }

  setLevels(levels: readonly LogLevel[]) {
    this.update({ levels: [...levels] }, false);
  }

  setOrigins(origins: readonly LogOrigin[]) {
    this.update({ origins: [...origins] }, false);
  }

  setText(text: string) {
    this.update({ text }, true);
  }

  setTags(tags: string) {
    this.update({ tags }, true);
  }

  addContext(entry: LogContextFilter) {
    const value = entry.value.trim();

    if (value && !this.filterState().context.some((known) => known.key === entry.key && known.value === value)) {
      this.update({ context: [...this.filterState().context, { key: entry.key, value }] }, false);
    }
  }

  removeContext(entry: LogContextFilter) {
    this.update({ context: this.filterState().context.filter((known) => known.key !== entry.key || known.value !== entry.value) }, false);
  }

  setOrder(order: LogsOrder) {
    this.orderState.set(order);
  }

  pause() {
    if (this.stateState() === 'live' || this.stateState() === 'disconnected') {
      this.paused = true;
      this.stateState.set('paused');
    }
  }

  /** Resumes from the stored cursor, fetching what arrived during the pause. */
  resume() {
    if (this.paused) {
      this.paused = false;
      this.stateState.set(this.runtime.connection() === 'connection.disconnected' ? 'disconnected' : 'live');
      this.follow();
    }
  }

  /** Hides everything up to the current cursor in this tab; nothing changes on the server. */
  clear() {
    if (!this.cursor) {
      return;
    }

    this.markState.set(this.cursor);
    this.recordsState.set([]);
    this.olderCursor = null;
    this.hasOlderState.set(false);
    this.gapState.set(null);
  }

  /** Loads the records before the oldest one shown, never past the clearing mark. */
  async loadOlder() {
    const visit = this.visit;
    const before = this.olderCursor;

    if (!before || this.olderLoadingState()) {
      return;
    }

    this.olderLoadingState.set(true);

    try {
      const page = await this.api.page(this.filterState(), { before, after: this.markState(), limit: PAGE_SIZE }, this.controller.signal);

      if (visit !== this.visit) {
        return;
      }

      const known = new Set(this.recordsState().map((record) => record.id));
      const older = page.records.filter((record) => !known.has(record.id));
      const room = Math.max(0, MAX_RECORDS - this.recordsState().length);

      this.recordsState.update((records) => [...older.slice(Math.max(0, older.length - room)), ...records]);
      this.olderCursor = page.olderCursor ?? null;
      this.hasOlderState.set(page.hasOlder && room > 0);
    } catch (error) {
      if (visit === this.visit) {
        this.errorState.set(errorMessage(error));
      }
    } finally {
      if (visit === this.visit) {
        this.olderLoadingState.set(false);
      }
    }
  }

  private update(change: Partial<LogFilter>, debounced: boolean) {
    this.filterState.update((filter) => ({ ...filter, ...change }));
    clearTimeout(this.debounce);

    if (debounced) {
      this.debounce = setTimeout(() => void this.reload(), FILTER_DEBOUNCE_MS);
    } else {
      void this.reload();
    }
  }

  private async load(visit: number) {
    const mark = this.markState();

    try {
      // After a clear, the view starts at the mark; otherwise at the newest records.
      const page = await this.api.page(this.filterState(), { after: mark, limit: PAGE_SIZE }, this.controller.signal);

      if (visit !== this.visit) {
        return;
      }

      if (page.gap === 'reset') {
        // The mark belonged to an earlier start of the server; it means nothing now.
        this.markState.set(null);
      }

      this.recordsState.set(page.records.slice(-MAX_RECORDS));
      this.cursor = page.cursor;
      this.olderCursor = page.olderCursor ?? null;
      this.hasOlderState.set(page.hasOlder && this.markState() === null);
      this.gapState.set(page.gap === 'retention' ? 'retention' : null);
      this.stateState.set(this.paused ? 'paused' : this.runtime.connection() === 'connection.disconnected' ? 'disconnected' : 'live');

      if (mark && page.records.length === PAGE_SIZE) {
        this.follow();
      }
    } catch (error) {
      if (visit === this.visit) {
        this.errorState.set(errorMessage(error));
        this.stateState.set('failure');
      }
    }
  }

  /** Fetches what arrived after the cursor, one request at a time, while live. */
  private follow() {
    if (this.paused || !this.cursor || this.stateState() === 'loading' || this.stateState() === 'failure') {
      return;
    }

    if (this.fetching) {
      this.pending = true;

      return;
    }

    const visit = this.visit;

    this.fetching = this.fetchAfter(visit).finally(() => {
      if (visit === this.visit) {
        this.fetching = null;

        if (this.pending) {
          this.pending = false;
          this.follow();
        }
      }
    });
  }

  private async fetchAfter(visit: number) {
    try {
      const page = await this.api.page(this.filterState(), { after: this.cursor, limit: PAGE_SIZE }, this.controller.signal);

      if (visit !== this.visit) {
        return;
      }

      if (page.gap) {
        this.replace(page);

        return;
      }

      this.append(page.records);
      this.cursor = page.cursor;

      if (page.records.length === PAGE_SIZE) {
        this.pending = true;
      }
    } catch (error) {
      if (visit === this.visit) {
        this.errorState.set(errorMessage(error));
      }
    }
  }

  /** A continuation the server could not serve: the view restarts from the newest records. */
  private replace(page: LogPage) {
    if (page.gap === 'reset') {
      this.markState.set(null);
    }

    this.recordsState.set(page.records.slice(-MAX_RECORDS));
    this.cursor = page.cursor;
    this.olderCursor = page.olderCursor ?? null;
    this.hasOlderState.set(page.hasOlder && this.markState() === null);
    this.gapState.set(page.gap ?? null);
  }

  private append(records: LogRecord[]) {
    if (records.length === 0) {
      return;
    }

    const next = [...this.recordsState(), ...records];
    const dropped = next.length - MAX_RECORDS;

    if (dropped > 0) {
      const kept = next.slice(dropped);

      this.olderCursor = kept[0]?.id ?? this.olderCursor;
      this.hasOlderState.set(true);
      this.recordsState.set(kept);
    } else {
      this.recordsState.set(next);
    }
  }

  private close() {
    this.visit++;
    clearTimeout(this.debounce);
    this.controller.abort();
  }
}
