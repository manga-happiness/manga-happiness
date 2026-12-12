import { DestroyRef, Injectable, inject, signal } from '@angular/core';
import { AutomationApi } from '../../../core/api/automation-api.js';
import type { ChapterChecks } from '../../../core/api/automation.models.js';
import { errorMessage } from '../../../core/api/api-errors.js';

const POLL_MS = 3000;

/**
 * Chapter checks and their runs. While a run is in progress the state is
 * read again every few seconds; an older response never replaces a newer one. Settings are saved
 * by the page's settings form, which hands the saved value to [apply].
 */
@Injectable()
export class ChapterChecksState {
  private readonly api = inject(AutomationApi);
  private readonly state = signal<ChapterChecks | null>(null);
  private readonly runningState = signal(false);
  private readonly errorState = signal('');
  private readonly statusState = signal('');
  private query = 0;
  private timer: ReturnType<typeof setTimeout> | undefined;
  private destroyed = false;

  readonly checks = this.state.asReadonly();
  /** True while a manual run is being started. */
  readonly starting = this.runningState.asReadonly();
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
      this.publish(query, await this.api.checks());
    } catch (error) {
      if (query === this.query) {
        this.errorState.set(errorMessage(error));
      }
    }
  }

  /** A value the server returned after saving the settings. */
  apply(value: ChapterChecks) {
    this.publish(++this.query, value);
  }

  async run() {
    const query = ++this.query;

    this.runningState.set(true);
    this.errorState.set('');
    this.statusState.set('');

    try {
      await this.api.runCheck();
      this.publish(query, await this.api.checks());
      this.statusState.set('checks.started');
    } catch (error) {
      this.errorState.set(errorMessage(error));
    } finally {
      this.runningState.set(false);
    }
  }

  private publish(query: number, value: ChapterChecks) {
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
