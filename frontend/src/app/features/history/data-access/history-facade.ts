import { DestroyRef, Injectable, computed, inject, signal } from '@angular/core';
import { errorMessage } from '../../../core/api/api-errors.js';
import { ReadingHistoryApi } from '../../../core/api/reading-history-api.js';
import type { ReadingHistoryEntry } from '../../../core/api/reading-history.models.js';

@Injectable()
export class HistoryFacade {
  private readonly api = inject(ReadingHistoryApi);
  private readonly entriesState = signal<ReadingHistoryEntry[]>([]);
  private readonly cursor = signal<string | null>(null);
  private readonly loadingState = signal(false);
  private readonly savingState = signal(false);
  private readonly errorState = signal('');
  private controller = new AbortController();
  private visit = 0;
  private destroyed = false;

  readonly entries = this.entriesState.asReadonly();
  readonly hasMore = computed(() => this.cursor() !== null);
  readonly loading = this.loadingState.asReadonly();
  readonly saving = this.savingState.asReadonly();
  readonly error = this.errorState.asReadonly();

  constructor() {
    inject(DestroyRef).onDestroy(() => {
      this.destroyed = true;
      this.visit++;
      this.controller.abort();
    });
  }

  reload(): Promise<void> {
    this.controller.abort();
    this.controller = new AbortController();
    this.cursor.set(null);

    return this.load(null, ++this.visit);
  }

  loadMore(): Promise<void> {
    const cursor = this.cursor();

    return cursor === null || this.loading() ? Promise.resolve() : this.load(cursor, this.visit);
  }

  remove(libraryId: string) {
    return this.mutate(() => this.api.remove(libraryId));
  }

  clear() {
    return this.mutate(() => this.api.clear());
  }

  private async load(cursor: string | null, visit: number) {
    this.loadingState.set(true);
    this.errorState.set('');

    try {
      const page = await this.api.page(cursor, this.controller.signal);

      if (this.visit !== visit) {
        return;
      }

      const entries = cursor === null ? [] : this.entries();
      const seen = new Set(entries.map((entry) => entry.libraryId));

      this.entriesState.set([...entries, ...page.entries.filter((entry) => !seen.has(entry.libraryId))]);
      this.cursor.set(page.nextCursor);
    } catch (error) {
      if (this.visit === visit) {
        this.errorState.set(errorMessage(error));
      }
    } finally {
      if (this.visit === visit) {
        this.loadingState.set(false);
      }
    }
  }

  private async mutate(action: () => Promise<void>) {
    if (this.saving()) {
      return;
    }

    this.savingState.set(true);
    this.errorState.set('');

    try {
      await action();

      if (!this.destroyed) {
        await this.reload();
      }
    } catch (error) {
      if (!this.destroyed) {
        this.errorState.set(errorMessage(error));
      }
    } finally {
      this.savingState.set(false);
    }
  }
}
