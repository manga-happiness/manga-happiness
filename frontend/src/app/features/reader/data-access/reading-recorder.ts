import { HttpErrorResponse } from '@angular/common/http';
import { DestroyRef, Injectable, inject } from '@angular/core';
import { ReadingProgressApi } from '../../../core/api/reading-progress-api.js';
import type { ChapterIdentity } from '../../../core/api/reader.models.js';
import type {
  ChapterProgress,
  ProgressConflict,
  ProgressWrite,
  ReadingPosition,
  ReadingState,
} from '../../../core/api/reading-progress.models.js';
import { samePosition } from '../reading-position.js';

/** At most one position save per interval and tab. */
export const SAVE_INTERVAL_MS = 2000;

/** Progress of one chapter as one reader visit sees it; responses only ever update their own visit. */
class Visit {
  revision: number;
  state: ReadingState | null;
  saved: ReadingPosition | null;
  pending: ReadingPosition | null = null;
  writing: Promise<void> | null = null;
  completing = false;
  timer: ReturnType<typeof setTimeout> | undefined;
  lastWrite = Number.NEGATIVE_INFINITY;

  constructor(
    readonly token: number,
    readonly chapter: ChapterIdentity,
    progress: ChapterProgress | null | undefined,
  ) {
    this.revision = progress?.revision ?? 0;
    this.state = progress?.state ?? null;
    this.saved = progress?.position ?? null;
  }

  adopt(progress: ChapterProgress | null | undefined) {
    this.revision = progress?.revision ?? 0;
    this.state = progress?.state ?? null;
    this.saved = progress?.position ?? null;
  }
}

/**
 * Saves the reading position the reader actually displayed and the chapter completion. Saves of a
 * visit are serialized and throttled, carry the revision the visit last saw, and a conflict adopts
 * the stored progress and drops that save: late saves of another tab, of an earlier visit or from
 * before a manual mark never overwrite newer progress. Changing chapter or leaving saves the last
 * displayed position, and so does hiding the page.
 */
@Injectable()
export class ReadingRecorder {
  private readonly api = inject(ReadingProgressApi);
  private current: Visit | undefined;
  private now: () => number = () => Date.now();

  constructor() {
    inject(DestroyRef, { optional: true })?.onDestroy(() => this.end());
  }

  /** Starts recording a reader visit; the same token keeps the running visit. */
  begin(token: number, chapter: ChapterIdentity, progress: ChapterProgress | null | undefined): void {
    if (this.current?.token === token) {
      return;
    }

    this.end();
    this.current = new Visit(token, chapter, progress);
  }

  /** The screen starting at [position] was displayed with its images loaded. */
  displayed(position: ReadingPosition | null): void {
    const visit = this.current;

    if (!visit || !position || visit.state === 'read' || visit.completing) {
      return;
    }

    if (position.sourcePage === 0 && visit.state !== 'reading') {
      return;
    }

    if (visit.state === 'reading' && samePosition(visit.saved, position)) {
      visit.pending = null;

      return;
    }

    visit.pending = position;
    this.schedule(visit);
  }

  /** The end of the chapter was displayed; repeated calls after success do nothing. */
  async complete(): Promise<void> {
    const visit = this.current;

    if (!visit || visit.state === 'read' || visit.completing) {
      return;
    }

    visit.completing = true;
    visit.pending = null;
    clearTimeout(visit.timer);

    try {
      await visit.writing;
      this.accept(visit, await this.api.complete(visit.chapter, visit.revision));
    } catch (error) {
      // A conflict adopts the stored progress; reaching the end again completes on that revision.
      this.conflict(visit, error);
    } finally {
      visit.completing = false;
    }
  }

  /** Saves the pending position now; resolves when the visit has nothing left to send. */
  async flush(): Promise<void> {
    const visit = this.current;

    if (!visit) {
      return;
    }

    clearTimeout(visit.timer);
    visit.timer = undefined;
    await this.drain(visit);
  }

  /** The page is being hidden: the pending position is saved at once instead of after the interval. */
  flushOnHide(): void {
    void this.flush();
  }

  /** Ends the visit, sending its last displayed position. */
  end(): void {
    const visit = this.current;

    this.current = undefined;

    if (visit) {
      clearTimeout(visit.timer);
      void this.drain(visit);
    }
  }

  /** For tests: a controllable clock. */
  useClock(now: () => number): void {
    this.now = now;
  }

  private schedule(visit: Visit) {
    if (visit.timer || visit.writing) {
      return;
    }

    const wait = Math.max(0, visit.lastWrite + SAVE_INTERVAL_MS - this.now());

    visit.timer = setTimeout(() => {
      visit.timer = undefined;
      void this.drain(visit);
    }, wait);
  }

  private drain(visit: Visit): Promise<void> {
    if (!visit.pending || visit.completing) {
      return visit.writing ?? Promise.resolve();
    }

    visit.writing ??= (async () => {
      try {
        while (visit.pending && !visit.completing) {
          const position = visit.pending;

          visit.pending = null;
          visit.lastWrite = this.now();

          try {
            this.accept(visit, await this.api.savePosition(visit.chapter, position, visit.revision));
          } catch (error) {
            if (this.conflict(visit, error)) {
              visit.pending = null;
            } else if (retryable(error)) {
              // Unreachable server: the position is sent again with the next save, unless a newer one replaced it.
              visit.pending ??= position;
            }

            return;
          }
        }
      } finally {
        visit.writing = null;

        if (visit.pending && visit === this.current) {
          this.schedule(visit);
        }
      }
    })();

    return visit.writing;
  }

  private accept(visit: Visit, write: ProgressWrite) {
    visit.adopt(write.progress);
  }

  /** Adopts the stored progress of a conflict; false for any other failure, which keeps the revision. */
  private conflict(visit: Visit, error: unknown): boolean {
    if (error instanceof HttpErrorResponse && error.status === 409) {
      const body = error.error as Partial<ProgressConflict> | null;

      if (body?.code === 'PROGRESS_CONFLICT') {
        visit.adopt(body.progress);

        return true;
      }
    }

    return false;
  }
}

function retryable(error: unknown): boolean {
  return error instanceof HttpErrorResponse && (error.status === 0 || error.status >= 500);
}
