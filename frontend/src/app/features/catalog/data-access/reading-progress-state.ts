import { DestroyRef, Injectable, inject, signal } from '@angular/core';
import { errorMessage } from '../../../core/api/api-errors.js';
import type { ChapterIdentity } from '../../../core/api/reader.models.js';
import { ReadingProgressApi } from '../../../core/api/reading-progress-api.js';
import type { ChapterProgress, NextReading } from '../../../core/api/reading-progress.models.js';

/** The work whose progress is shown: the identity its chapters carry. */
export interface ProgressWork {
  sourceId: string;
  mangaId: string;
}

/**
 * The signed-in user's progress on the work shown by the details panel, for every role. Each load
 * or mark is guarded by a token, so a late answer of another work never replaces the current one,
 * and a mark loads the next reading action again from the server.
 */
@Injectable()
export class ReadingProgressState {
  private readonly api = inject(ReadingProgressApi);
  private readonly chaptersState = signal<ReadonlyMap<string, ChapterProgress>>(new Map());
  private readonly nextState = signal<NextReading | null>(null);
  private readonly loadingState = signal(false);
  private readonly errorState = signal('');
  private readonly markingState = signal<ReadonlySet<string>>(new Set());
  private readonly markingPreviousState = signal(false);
  private readonly markErrorState = signal('');
  private work: ProgressWork | undefined;
  private operation = 0;
  private controller: AbortController | undefined;

  /** Progress by chapter id of the current work. */
  readonly chapters = this.chaptersState.asReadonly();
  readonly next = this.nextState.asReadonly();
  readonly loading = this.loadingState.asReadonly();
  readonly error = this.errorState.asReadonly();
  /** Chapter ids with a mark in flight. */
  readonly marking = this.markingState.asReadonly();
  readonly markingPrevious = this.markingPreviousState.asReadonly();
  readonly markError = this.markErrorState.asReadonly();

  constructor() {
    inject(DestroyRef).onDestroy(() => {
      this.operation++;
      this.work = undefined;
      this.controller?.abort();
    });
  }

  /** Loads the work's progress; the same work keeps what is shown while it reloads. */
  async load(work: ProgressWork): Promise<void> {
    const same = this.work?.sourceId === work.sourceId && this.work.mangaId === work.mangaId;
    const operation = ++this.operation;

    this.controller?.abort();
    this.controller = new AbortController();

    if (!same) {
      this.work = work;
      this.chaptersState.set(new Map());
      this.nextState.set(null);
      this.markErrorState.set('');
    }

    this.loadingState.set(true);
    this.errorState.set('');

    try {
      const value = await this.api.work(work.sourceId, work.mangaId, this.controller.signal);

      if (operation !== this.operation) {
        return;
      }

      this.chaptersState.set(new Map(value.chapters.map((chapter) => [chapter.chapterId, chapter])));
      this.nextState.set(value.next);
    } catch (error) {
      if (operation === this.operation) {
        this.errorState.set(errorMessage(error));
      }
    } finally {
      if (operation === this.operation) {
        this.loadingState.set(false);
      }
    }
  }

  /** Loads the current work again, after reading or a synchronization changed it. */
  async reload(): Promise<void> {
    if (this.work) {
      await this.load(this.work);
    }
  }

  /** Marks one chapter read or unread; unread clears its saved position. */
  async mark(chapter: ChapterIdentity, read: boolean): Promise<void> {
    const work = this.work;

    if (!work || this.markingPrevious() || this.markingState().has(chapter.chapterId)) {
      return;
    }

    this.markingState.update((marking) => new Set(marking).add(chapter.chapterId));
    this.markErrorState.set('');

    try {
      const written = await this.api.mark(chapter, read);

      if (this.work !== work) {
        return;
      }

      this.chaptersState.update((chapters) => {
        const next = new Map(chapters);

        if (written.progress) {
          next.set(chapter.chapterId, written.progress);
        } else {
          next.delete(chapter.chapterId);
        }

        return next;
      });
      await this.load(work);
    } catch (error) {
      if (this.work === work) {
        this.markErrorState.set(errorMessage(error));
      }
    } finally {
      this.markingState.update((marking) => {
        const next = new Set(marking);

        next.delete(chapter.chapterId);

        return next;
      });
    }
  }

  /** Marks the chapters before the chosen one using the server's current reading order. */
  async markPrevious(chapter: ChapterIdentity): Promise<void> {
    const work = this.work;

    if (!work || this.markingPrevious() || this.markingState().size) {
      return;
    }

    this.markingPreviousState.set(true);
    this.markErrorState.set('');

    try {
      await this.api.markPrevious(chapter);

      if (this.work === work) {
        await this.load(work);
      }
    } catch (error) {
      if (this.work === work) {
        this.markErrorState.set(errorMessage(error));
      }
    } finally {
      this.markingPreviousState.set(false);
    }
  }
}
