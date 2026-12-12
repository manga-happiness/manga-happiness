import { Injectable, inject, signal } from '@angular/core';
import { errorMessage } from '../../../core/api/api-errors.js';
import { ReaderPreferencesApi } from '../../../core/api/reader-preferences-api.js';
import { DEFAULT_READER_OPTIONS } from '../../../core/api/reader.models.js';
import type { ReaderOptions } from '../../../core/api/reader.models.js';

/**
 * The signed-in user's default reader options on the Preferências screen. Edits stay a draft until
 * the page's "Salvar" writes them; a failed save keeps the draft for review. "Apply to all works"
 * discards every customization of this user only.
 */
@Injectable()
export class ReaderDefaults {
  private readonly api = inject(ReaderPreferencesApi);
  private readonly confirmedState = signal<ReaderOptions>(DEFAULT_READER_OPTIONS);
  private readonly draftState = signal<ReaderOptions>(DEFAULT_READER_OPTIONS);
  private readonly loadingState = signal(false);
  private readonly loadedState = signal(false);
  private readonly loadErrorState = signal('');
  private readonly discardingState = signal(false);
  private readonly discardErrorState = signal('');
  private readonly discardedState = signal<number | null>(null);
  private operation = 0;

  readonly confirmed = this.confirmedState.asReadonly();
  readonly draft = this.draftState.asReadonly();
  readonly loading = this.loadingState.asReadonly();
  readonly loadError = this.loadErrorState.asReadonly();
  readonly loaded = this.loadedState.asReadonly();
  readonly discarding = this.discardingState.asReadonly();
  readonly discardError = this.discardErrorState.asReadonly();
  /** How many customizations the last "Apply to all works" discarded. */
  readonly discarded = this.discardedState.asReadonly();

  async load(): Promise<void> {
    const token = ++this.operation;

    this.loadingState.set(true);
    this.loadErrorState.set('');

    try {
      const value = await this.api.defaults();

      if (token === this.operation) {
        this.confirmedState.set(value);
        this.draftState.set(value);
        this.loadedState.set(true);
      }
    } catch (error) {
      if (token === this.operation) {
        this.loadErrorState.set(errorMessage(error));
      }
    } finally {
      if (token === this.operation) {
        this.loadingState.set(false);
      }
    }
  }

  edit(patch: Partial<ReaderOptions>): void {
    this.draftState.update((draft) => ({ ...draft, ...patch }));
  }

  /** The defaults the page's "Salvar" confirmed; the draft starts again from them. */
  confirm(saved: ReaderOptions): void {
    this.confirmedState.set(saved);
    this.draftState.set(saved);
  }

  /** Deletes every per-work customization; call only after the user confirmed. */
  async discardCustomizations(): Promise<void> {
    if (this.discardingState()) {
      return;
    }

    this.discardingState.set(true);
    this.discardErrorState.set('');
    this.discardedState.set(null);

    try {
      this.discardedState.set((await this.api.useDefaultEverywhere()).deleted);
    } catch (error) {
      this.discardErrorState.set(errorMessage(error));
    } finally {
      this.discardingState.set(false);
    }
  }
}
