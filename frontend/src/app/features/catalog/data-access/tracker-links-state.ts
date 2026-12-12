import { DestroyRef, Injectable, inject, signal } from '@angular/core';
import { errorMessage } from '../../../core/api/api-errors.js';
import { TrackerLinksApi } from '../../../core/api/tracker-links-api.js';
import { TrackersApi } from '../../../core/api/trackers-api.js';
import type {
  TrackerConnection,
  TrackerEntry,
  TrackerLink,
  TrackerProvider,
  TrackerSyncResult,
  TrackerWork,
} from '../../../core/api/trackers.models.js';

/** The list entry of one linked connection: loading, loaded (null when not in the list) or failed. */
export interface EntryState {
  loading: boolean;
  entry: TrackerEntry | null;
  error: string;
  saving: boolean;
  saved: boolean;
  /** The counter local reading gives the work, read with the entry. */
  localChapters: number | null;
}
import type { ProgressWork } from './reading-progress-state.js';

/**
 * The signed-in user's tracker links of the work shown by the details panel, for every role. A
 * link changes only by an explicit choice in the dialog; every load, search and change is guarded
 * by a token, so a late answer of another work or search never replaces the current one.
 */
@Injectable()
export class TrackerLinksState {
  private readonly api = inject(TrackerLinksApi);
  private readonly trackers = inject(TrackersApi);
  private readonly connectionsState = signal<TrackerConnection[]>([]);
  private readonly providersState = signal<TrackerProvider[]>([]);
  private readonly linksState = signal<TrackerLink[]>([]);
  private readonly loadErrorState = signal('');
  private readonly resultsState = signal<TrackerWork[] | null>(null);
  private readonly searchingState = signal(false);
  private readonly searchErrorState = signal('');
  private readonly changingState = signal(false);
  private readonly changeErrorState = signal('');
  private readonly syncFailuresState = signal<TrackerSyncResult[]>([]);
  private readonly entriesState = signal<ReadonlyMap<string, EntryState>>(new Map());
  private readonly localChangesState = signal(0);
  private readonly readyState = signal(false);
  private work: ProgressWork | undefined;
  private operation = 0;
  private searchOperation = 0;
  private synchronized = '';
  private alive = true;

  /** The user's own connections; the dialog offers them all. */
  readonly connections = this.connectionsState.asReadonly();
  readonly links = this.linksState.asReadonly();
  readonly loadError = this.loadErrorState.asReadonly();
  /** Search results, or null before the first search. */
  readonly results = this.resultsState.asReadonly();
  readonly searching = this.searchingState.asReadonly();
  readonly searchError = this.searchErrorState.asReadonly();
  readonly changing = this.changingState.asReadonly();
  readonly changeError = this.changeErrorState.asReadonly();
  /** Connections whose last synchronization on open failed, with the reason. */
  readonly syncFailures = this.syncFailuresState.asReadonly();
  /** The list entry of each linked connection, by connection id. */
  readonly entries = this.entriesState.asReadonly();
  /**
   * Grows whenever the server may have changed the user's read marks of the work: a link that
   * synchronized on the spot or a counter saved by hand. The details panel reloads its progress.
   */
  readonly localChanges = this.localChangesState.asReadonly();
  /** True once the connections and the links of the current work were loaded, or failed to load. */
  readonly ready = this.readyState.asReadonly();

  constructor() {
    inject(DestroyRef).onDestroy(() => (this.alive = false));
  }

  async load(work: ProgressWork): Promise<void> {
    const same = this.work?.sourceId === work.sourceId && this.work.mangaId === work.mangaId;
    const operation = ++this.operation;

    this.work = work;

    if (!same) {
      this.readyState.set(false);
      this.linksState.set([]);
      this.syncFailuresState.set([]);
      this.entriesState.set(new Map());
    }

    this.loadErrorState.set('');

    try {
      const [trackers, links] = await Promise.all([this.trackers.list(), this.api.links(work.sourceId, work.mangaId)]);

      if (this.alive && operation === this.operation) {
        this.connectionsState.set(trackers.connections);
        this.providersState.set(trackers.providers);
        this.linksState.set(links.links);
        this.readyState.set(true);
      }
    } catch (error) {
      if (this.alive && operation === this.operation) {
        this.loadErrorState.set(errorMessage(error));
        this.readyState.set(true);
      }
    }
  }

  providerName(id: string): string {
    return this.providersState().find((provider) => provider.id === id)?.name ?? id;
  }

  linkOf(connectionId: string): TrackerLink | undefined {
    return this.linksState().find((link) => link.connectionId === connectionId);
  }

  /** Clears the previous search when the dialog opens again. */
  resetSearch() {
    this.searchOperation++;
    this.resultsState.set(null);
    this.searchingState.set(false);
    this.searchErrorState.set('');
    this.changeErrorState.set('');
  }

  async search(connectionId: string, query: string): Promise<void> {
    const text = query.trim();

    if (!text) {
      return;
    }

    const operation = ++this.searchOperation;

    this.searchingState.set(true);
    this.searchErrorState.set('');

    try {
      const results = await this.trackers.search(connectionId, text);

      if (this.alive && operation === this.searchOperation) {
        this.resultsState.set(results);
      }
    } catch (error) {
      if (this.alive && operation === this.searchOperation) {
        this.resultsState.set(null);
        this.searchErrorState.set(errorMessage(error));
      }
    } finally {
      if (this.alive && operation === this.searchOperation) {
        this.searchingState.set(false);
      }
    }
  }

  /** Saves the explicitly chosen result as the connection's link of this work. */
  async link(connectionId: string, result: TrackerWork): Promise<boolean> {
    return this.change(async (work) => {
      const saved = await this.api.link(work.sourceId, work.mangaId, connectionId, result);

      this.linksState.update((links) => [...links.filter((link) => link.connectionId !== connectionId), saved]);
      this.setEntry(connectionId, null);
      this.localChangesState.update((count) => count + 1);
    });
  }

  async unlink(connectionId: string): Promise<boolean> {
    return this.change(async (work) => {
      await this.api.unlink(work.sourceId, work.mangaId, connectionId);
      this.linksState.update((links) => links.filter((link) => link.connectionId !== connectionId));
      this.setEntry(connectionId, null);
    });
  }

  /** Reads the linked work in the account's list from the provider. */
  async loadEntry(connectionId: string): Promise<void> {
    const work = this.work;

    if (!work) {
      return;
    }

    this.patchEntry(connectionId, { loading: true, error: '', saved: false });

    try {
      const { entry, localChapters } = await this.api.entry(work.sourceId, work.mangaId, connectionId);

      if (this.alive && this.work === work) {
        this.patchEntry(connectionId, { loading: false, entry, localChapters: localChapters ?? null });
      }
    } catch (error) {
      if (this.alive && this.work === work) {
        this.patchEntry(connectionId, { loading: false, error: errorMessage(error) });
      }
    }
  }

  /** Saves the user's edit of the linked work in the account's list. */
  async saveEntry(connectionId: string, entry: TrackerEntry): Promise<boolean> {
    const work = this.work;

    if (!work || this.entriesState().get(connectionId)?.saving) {
      return false;
    }

    this.patchEntry(connectionId, { saving: true, error: '', saved: false });

    try {
      const saved = await this.api.saveEntry(work.sourceId, work.mangaId, connectionId, entry);

      if (this.alive && this.work === work) {
        this.patchEntry(connectionId, { saving: false, saved: true, entry: saved.entry });
        this.linksState.update((links) =>
          links.map((link) =>
            link.connectionId === connectionId ? { ...link, remoteProgress: saved.entry.chaptersRead, pending: false } : link,
          ),
        );
        this.localChangesState.update((count) => count + 1);
      }

      return true;
    } catch (error) {
      if (this.alive && this.work === work) {
        this.patchEntry(connectionId, { saving: false, error: errorMessage(error) });
      }

      return false;
    }
  }

  private setEntry(connectionId: string, state: EntryState | null) {
    this.entriesState.update((entries) => {
      const next = new Map(entries);

      if (state) {
        next.set(connectionId, state);
      } else {
        next.delete(connectionId);
      }

      return next;
    });
  }

  private patchEntry(connectionId: string, patch: Partial<EntryState>) {
    const current = this.entriesState().get(connectionId) ?? {
      loading: false,
      entry: null,
      error: '',
      saving: false,
      saved: false,
      localChapters: null,
    };

    this.setEntry(connectionId, { ...current, ...patch });
  }

  /**
   * Opening a library work: synchronizes once per work and page visit. Resolves true when chapters
   * were marked read here, so the caller loads the reading progress again.
   */
  async synchronize(work: ProgressWork): Promise<boolean> {
    const key = `${work.sourceId}\u0000${work.mangaId}`;

    if (this.synchronized === key) {
      return false;
    }

    this.synchronized = key;

    try {
      const { results } = await this.api.synchronize(work.sourceId, work.mangaId);

      if (!this.alive || this.work?.sourceId !== work.sourceId || this.work.mangaId !== work.mangaId) {
        return false;
      }

      this.syncFailuresState.set(results.filter((result) => result.outcome === 'failed'));
      await this.load(work);

      return results.some((result) => result.outcome === 'imported' && result.markedRead > 0);
    } catch {
      // Opening the work never depends on the trackers; the links show their own state.
      return false;
    }
  }

  private async change(action: (work: ProgressWork) => Promise<void>): Promise<boolean> {
    const work = this.work;

    if (!work || this.changingState()) {
      return false;
    }

    this.changingState.set(true);
    this.changeErrorState.set('');

    try {
      await action(work);

      return true;
    } catch (error) {
      if (this.alive) {
        this.changeErrorState.set(errorMessage(error));
      }

      return false;
    } finally {
      if (this.alive) {
        this.changingState.set(false);
      }
    }
  }
}
