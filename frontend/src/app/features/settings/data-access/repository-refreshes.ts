import { DestroyRef, Injectable, inject, signal } from '@angular/core';
import { AutomationApi } from '../../../core/api/automation-api.js';
import type { RepositoryRefreshes } from '../../../core/api/automation.models.js';
import { errorMessage } from '../../../core/api/api-errors.js';

const POLL_MS = 2000;

/**
 * The scheduled refresh of every repository index. While a run is in
 * progress the state is read again every few seconds; an older response never replaces a newer
 * one. The interval form hands the saved value to [apply].
 */
@Injectable()
export class RepositoryRefreshesState {
  private readonly api = inject(AutomationApi);
  private readonly state = signal<RepositoryRefreshes | null>(null);
  private readonly startingState = signal(false);
  private readonly errorState = signal('');
  private readonly statusState = signal('');
  private query = 0;
  private timer: ReturnType<typeof setTimeout> | undefined;
  private destroyed = false;

  readonly refreshes = this.state.asReadonly();
  /** True while a manual run is being started. */
  readonly starting = this.startingState.asReadonly();
  /** Load and manual run feedback; saving reports through the tab. */
  readonly error = this.errorState.asReadonly();
  readonly status = this.statusState.asReadonly();

  constructor() {
    inject(DestroyRef).onDestroy(() => {
      this.destroyed = true;
      this.query++;
      clearTimeout(this.timer);
    });
  }

  async load() {
    const query = ++this.query;

    if (!this.state()) {
      this.errorState.set('');
    }

    try {
      this.publish(query, await this.api.repositoryRefreshes());
    } catch (error) {
      if (query === this.query) {
        this.errorState.set(errorMessage(error));
      }
    }
  }

  /** A value the server returned after saving the interval. */
  apply(value: RepositoryRefreshes) {
    this.publish(++this.query, value);
  }

  async run() {
    const query = ++this.query;

    this.startingState.set(true);
    this.errorState.set('');
    this.statusState.set('');

    try {
      await this.api.runRepositoryRefresh();
      this.publish(query, await this.api.repositoryRefreshes());
      this.statusState.set('repositoryRefresh.started');
    } catch (error) {
      if (query === this.query) {
        this.errorState.set(errorMessage(error));
      }
    } finally {
      this.startingState.set(false);
    }
  }

  private publish(query: number, value: RepositoryRefreshes) {
    if (query !== this.query || this.destroyed) {
      return;
    }

    this.state.set(value);
    clearTimeout(this.timer);

    if (value.running) {
      this.timer = setTimeout(() => void this.load(), POLL_MS);
    }
  }
}
