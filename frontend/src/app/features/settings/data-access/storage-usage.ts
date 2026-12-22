import { DestroyRef, Injectable, inject, signal } from '@angular/core';
import { HttpErrorResponse } from '@angular/common/http';
import { StorageApi } from '../../../core/api/storage-api.js';
import { errorMessage } from '../../../core/api/api-errors.js';
import type { StorageCleanup, StorageUsage as Usage } from '../../../core/api/storage.models.js';

export type StorageKind = 'covers' | 'thumbnails' | 'chapters';

/** Outcome of the last deletion: what it freed and, for chapters, what it could not remove. */
export interface StorageResult {
  kind: StorageKind;
  freedBytes: number;
  removed: number;
  failed: number;
}

/**
 * Storage usage of the settings screen and its bulk deletions. One deletion runs at a time; every
 * deletion (successful or not) measures again. Late measurements of an older load are ignored and
 * nothing is published after the owner is destroyed.
 */
@Injectable()
export class StorageUsage {
  private readonly api = inject(StorageApi);

  private readonly usageState = signal<Usage | null>(null);
  private readonly loadingState = signal(false);
  private readonly loadErrorState = signal('');
  private readonly runningState = signal<StorageKind | null>(null);
  private readonly resultState = signal<StorageResult | null>(null);
  private readonly errorState = signal('');

  readonly usage = this.usageState.asReadonly();
  readonly loading = this.loadingState.asReadonly();
  readonly loadError = this.loadErrorState.asReadonly();
  readonly running = this.runningState.asReadonly();
  /** Last deletion result; a partial chapter deletion also sets [error]. */
  readonly result = this.resultState.asReadonly();
  readonly error = this.errorState.asReadonly();

  private loadToken = 0;
  private reads: AbortController | undefined;
  private destroyed = false;

  constructor() {
    inject(DestroyRef).onDestroy(() => {
      this.destroyed = true;
      this.reads?.abort();
    });
  }

  /** Measures again; a failure hides the figures instead of keeping stale ones. */
  async load() {
    const token = ++this.loadToken;

    this.reads?.abort();
    const reads = (this.reads = new AbortController());

    this.loadingState.set(true);

    try {
      const usage = await this.api.usage(reads.signal);

      if (this.stale(token)) {
        return;
      }

      this.usageState.set(usage);
      this.loadErrorState.set('');
    } catch (error) {
      if (this.stale(token)) {
        return;
      }

      this.usageState.set(null);
      this.loadErrorState.set(errorMessage(error));
    } finally {
      if (!this.stale(token)) {
        this.loadingState.set(false);
      }
    }
  }

  /** Runs a confirmed deletion; returns false when another deletion is already running here. */
  async delete(kind: StorageKind): Promise<boolean> {
    if (this.runningState() || this.destroyed) {
      return false;
    }

    this.runningState.set(kind);
    this.resultState.set(null);
    this.errorState.set('');

    try {
      const cleanup = await (kind === 'covers'
        ? this.api.deleteCovers()
        : kind === 'thumbnails'
          ? this.api.deleteThumbnails()
          : this.api.deleteChapters());

      if (this.destroyed) {
        return true;
      }

      this.resultState.set(result(kind, cleanup));
    } catch (error) {
      if (this.destroyed) {
        return true;
      }

      const partial = partialCleanup(error);

      if (partial) {
        this.resultState.set(result(kind, partial));
      }

      this.errorState.set(errorMessage(error));
    } finally {
      if (!this.destroyed) {
        this.runningState.set(null);
      }
    }

    await this.load();

    return true;
  }

  private stale(token: number) {
    return this.destroyed || token !== this.loadToken;
  }
}

function result(kind: StorageKind, cleanup: StorageCleanup): StorageResult {
  return {
    kind,
    freedBytes: cleanup.freedBytes,
    removed: cleanup.removed ?? 0,
    failed: cleanup.failed ?? 0,
  };
}

/** Counts carried by a `STORAGE_PARTIAL_CLEANUP` response. */
function partialCleanup(error: unknown): StorageCleanup | null {
  if (!(error instanceof HttpErrorResponse)) {
    return null;
  }

  const body: unknown = error.error;

  if (!body || typeof body !== 'object' || !('code' in body) || body.code !== 'STORAGE_PARTIAL_CLEANUP') {
    return null;
  }

  const value = body as Partial<StorageCleanup>;

  return typeof value.freedBytes === 'number'
    ? { freedBytes: value.freedBytes, removed: value.removed ?? 0, failed: value.failed ?? 0 }
    : null;
}
