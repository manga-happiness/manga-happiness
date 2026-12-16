import { DestroyRef, Injectable, inject, signal } from '@angular/core';
import { AutomationApi } from '../../../core/api/automation-api.js';
import type { CheckItem } from '../../../core/api/automation.models.js';
import { errorMessage } from '../../../core/api/api-errors.js';

/**
 * The works of one chapter check, loaded page by page in check order. A page that answers after
 * another run was opened, or after its owner went away, is dropped.
 */
@Injectable()
export class CheckRunWorksState {
  private readonly api = inject(AutomationApi);
  private readonly itemsState = signal<CheckItem[]>([]);
  private readonly loadingState = signal(false);
  private readonly errorState = signal('');
  private readonly doneState = signal(false);
  private runId = '';
  private next: string | null = null;
  private reads = new AbortController();
  private visit = 0;

  readonly items = this.itemsState.asReadonly();
  readonly loading = this.loadingState.asReadonly();
  readonly error = this.errorState.asReadonly();
  /** True once the last page arrived. */
  readonly done = this.doneState.asReadonly();

  constructor() {
    inject(DestroyRef).onDestroy(() => this.reset());
  }

  /** Lists the works of [runId] from its first page. */
  async open(runId: string) {
    this.reset();
    this.runId = runId;
    this.itemsState.set([]);
    this.doneState.set(false);
    this.errorState.set('');
    await this.more();
  }

  /** Loads the next page, unless one is loading or the list ended. */
  async more() {
    if (!this.runId || this.loadingState() || this.doneState()) {
      return;
    }

    const visit = this.visit;

    this.loadingState.set(true);
    this.errorState.set('');

    try {
      const page = await this.api.checkItems(this.runId, this.next, this.reads.signal);

      if (visit !== this.visit) {
        return;
      }

      this.itemsState.update((items) => [...items, ...page.items]);
      this.next = page.next;
      this.doneState.set(page.next === null);
    } catch (error) {
      if (visit === this.visit) {
        this.errorState.set(errorMessage(error));
      }
    } finally {
      if (visit === this.visit) {
        this.loadingState.set(false);
      }
    }
  }

  private reset() {
    this.visit++;
    this.reads.abort();
    this.reads = new AbortController();
    this.next = null;
    this.loadingState.set(false);
  }
}
