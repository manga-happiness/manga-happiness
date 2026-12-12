import { DestroyRef, Injectable, inject, signal } from '@angular/core';
import { DownloadsApi } from '../../../core/api/downloads-api.js';
import { errorMessage } from '../../../core/api/api-errors.js';
import type { Manga } from '../../../core/api/catalog.models.js';
import { RuntimeStatus } from '../../../core/runtime-status/runtime-status.js';

/**
 * Download submission for the details panel, provided by the page that owns the flow. The panel
 * emits chapter IDs; this coordinator submits them and exposes the result. `reset()` invalidates
 * an in-flight submission for the view without cancelling durable jobs already admitted.
 */
@Injectable()
export class ChapterDownloads {
  private readonly api = inject(DownloadsApi);
  private readonly runtime = inject(RuntimeStatus);
  private readonly submittingState = signal(false);
  private readonly sentState = signal<number | null>(null);
  private readonly errorState = signal('');
  private operation = 0;

  readonly submitting = this.submittingState.asReadonly();
  /** Number of admitted jobs for the latest successful submission of the current view. */
  readonly sent = this.sentState.asReadonly();
  readonly error = this.errorState.asReadonly();

  constructor() {
    inject(DestroyRef).onDestroy(() => this.operation++);
  }

  reset() {
    this.operation++;
    this.submittingState.set(false);
    this.sentState.set(null);
    this.errorState.set('');
  }

  async submit(manga: Manga, chapterIds: string[]): Promise<boolean> {
    if (this.submittingState() || !chapterIds.length) {
      return false;
    }

    const operation = ++this.operation;

    this.submittingState.set(true);
    this.errorState.set('');
    this.sentState.set(null);

    try {
      const jobs = await this.api.submit(manga.sourceId, manga.id, chapterIds, manga.libraryId, manga.bindingRevision);

      if (operation !== this.operation) {
        return false;
      }

      this.sentState.set(jobs.length);
      await this.runtime.refresh();

      return true;
    } catch (error) {
      if (operation === this.operation) {
        this.errorState.set(errorMessage(error));
      }

      return false;
    } finally {
      if (operation === this.operation) {
        this.submittingState.set(false);
      }
    }
  }
}
