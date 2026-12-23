import { DestroyRef, Injectable, inject, signal } from '@angular/core';
import { Router } from '@angular/router';
import { LibraryApi } from '../../../core/api/library-api.js';
import { errorMessage, notFound } from '../../../core/api/api-errors.js';
import type { Details, RefreshPart } from '../../../core/api/catalog.models.js';
import { AuthSession } from '../../../core/auth/auth-session.js';
import { LibraryEntries } from '../../../core/library/library-entries.js';
import { mangaRoute } from '../../../core/library/manga-route.js';
import { RuntimeStatus } from '../../../core/runtime-status/runtime-status.js';

export interface MangaVisit {
  source: string;
  id: string;
  /** Navigation state preserved when the route is replaced by its canonical form. */
  state?: Record<string, unknown> | undefined;
}

/**
 * State of the dedicated manga page for the current route identity. A new identity starts a new
 * visit: late responses of the previous identity (load, refresh or remove) cannot replace data,
 * messages or indicators. The server resolves aliases; the canonical route replaces the URL.
 */
@Injectable()
export class MangaEntry {
  private readonly api = inject(LibraryApi);
  private readonly auth = inject(AuthSession);
  private readonly library = inject(LibraryEntries);
  private readonly runtime = inject(RuntimeStatus);
  private readonly router = inject(Router);

  private readonly dataState = signal<Details | null>(null);
  private readonly busyState = signal(false);
  private readonly refreshingPartState = signal<RefreshPart | null>(null);
  private readonly revalidatingChaptersState = signal(false);
  private readonly errorState = signal('');
  private readonly updatedState = signal(false);
  private readonly coverRefreshingState = signal(false);
  private readonly coverErrorState = signal('');
  private readonly coverUpdatedState = signal(false);

  readonly data = this.dataState.asReadonly();
  readonly busy = this.busyState.asReadonly();
  readonly refreshingPart = this.refreshingPartState.asReadonly();
  readonly revalidatingChapters = this.revalidatingChaptersState.asReadonly();
  readonly error = this.errorState.asReadonly();
  readonly updated = this.updatedState.asReadonly();
  readonly coverRefreshing = this.coverRefreshingState.asReadonly();
  readonly coverError = this.coverErrorState.asReadonly();
  readonly coverUpdated = this.coverUpdatedState.asReadonly();

  private visit: MangaVisit | undefined;
  private operation = 0;
  private reads: AbortController | undefined;
  /** Cover refreshes run beside detail operations; a new visit or a new refresh supersedes them. */
  private coverOperation = 0;

  constructor() {
    inject(DestroyRef).onDestroy(() => this.invalidate());
  }

  /** Starts a visit for a route identity; returns false when it is the visit already shown. */
  open(visit: MangaVisit): boolean {
    const shown = this.dataState()?.manga;
    const canonical = shown?.libraryId && mangaRoute(shown.librarySourceId ?? shown.sourceId, shown.libraryId);

    this.visit = visit;

    // Replacing an alias by the canonical route is the same visit, not a new identity.
    if (canonical && canonical === mangaRoute(visit.source, visit.id)) {
      return false;
    }

    this.invalidate();
    this.resetCover();
    this.dataState.set(null);
    this.errorState.set('');
    this.updatedState.set(false);
    void this.load();

    return true;
  }

  /**
   * Obtains the stored cover again. The new address replaces the shown one without reloading;
   * on failure the previous cover stays and a recoverable error is published.
   */
  async refreshCover() {
    const manga = this.dataState()?.manga;

    if (this.coverRefreshingState() || !manga?.libraryId || manga.sourceId === 'unknown') {
      return;
    }

    const libraryId = manga.libraryId;
    const token = ++this.coverOperation;
    const current = () => token === this.coverOperation && this.dataState()?.manga.libraryId === libraryId;

    this.coverRefreshingState.set(true);
    this.coverErrorState.set('');
    this.coverUpdatedState.set(false);

    try {
      const { coverUrl } = await this.api.refreshCover(libraryId);

      if (!current()) {
        return;
      }

      this.showCover(coverUrl, false);
    } catch (error) {
      if (current()) {
        this.coverErrorState.set(errorMessage(error));
      }
    } finally {
      if (current()) {
        this.coverRefreshingState.set(false);
      }
    }
  }

  /** The cover a person just uploaded replaces the shown one; a refresh still running no longer may. */
  coverChosen(coverUrl: string) {
    this.resetCover();
    this.showCover(coverUrl, true);
  }

  private showCover(coverUrl: string, coverChosen: boolean) {
    this.dataState.update((details) =>
      details
        ? {
            ...details,
            manga: { ...details.manga, coverUrl },
            ...(details.metadata ? { metadata: { ...details.metadata, coverStored: true, coverChosen } } : {}),
          }
        : details,
    );
    this.coverUpdatedState.set(true);
    // The library list and the downloads of this work receive the new address too.
    void this.library.reload().catch(() => undefined);
    void this.runtime.refresh();
  }

  async load() {
    const visit = this.visit;

    if (!visit) {
      return;
    }

    const token = this.begin();
    const reads = (this.reads = new AbortController());

    try {
      const details = await this.api.resolve(visit.source, visit.id, reads.signal);

      if (!this.current(token)) {
        return;
      }

      this.dataState.set(details);
      this.canonical(details);

      const { libraryId, bindingRevision } = details.manga;

      if (details.chaptersNeedRefresh && libraryId && bindingRevision && this.auth.hasRole('curator')) {
        this.revalidatingChaptersState.set(true);
        const refreshed = await this.api.revalidateChapters(libraryId, bindingRevision, reads.signal);

        if (this.current(token)) {
          this.dataState.set(refreshed);
        }
      }
    } catch (error) {
      if (!this.current(token)) {
        return;
      }

      if (!this.revalidatingChaptersState() && notFound(error)) {
        this.dataState.set(null);
      }

      this.errorState.set(errorMessage(error));
    } finally {
      if (this.current(token)) {
        this.finish();
      }
    }
  }

  async refresh(part: RefreshPart = 'ALL') {
    const manga = this.dataState()?.manga;
    const token = this.begin();

    this.refreshingPartState.set(part);
    this.updatedState.set(false);

    try {
      if (!manga?.libraryId || !manga.bindingRevision) {
        return;
      }

      const details = await this.api.refresh(manga.libraryId, manga.bindingRevision, part);

      if (!this.current(token)) {
        return;
      }

      this.dataState.set(details);
      this.updatedState.set(true);
    } catch (error) {
      if (!this.current(token)) {
        return;
      }

      if (notFound(error)) {
        this.dataState.set(null);
      }

      this.errorState.set(errorMessage(error));
    } finally {
      if (this.current(token)) {
        this.finish();
      }
    }
  }

  /** Result of a confirmed migration; supersedes any running request for the old binding. */
  replace(details: Details) {
    this.invalidate();
    this.resetCover();
    this.dataState.set(details);
    this.canonical(details);
    void this.runtime.refresh();
  }

  async remove() {
    const libraryId = this.dataState()?.manga.libraryId;

    if (this.busyState() || !libraryId) {
      return;
    }

    const token = this.begin();

    try {
      await this.library.remove(libraryId);
      void this.runtime.refresh();

      if (this.current(token)) {
        await this.router.navigateByUrl('/server-library');
      }
    } catch (error) {
      if (this.current(token)) {
        this.errorState.set(errorMessage(error));
      }
    } finally {
      if (this.current(token)) {
        this.finish();
      }
    }
  }

  private canonical(details: Details) {
    const manga = details.manga;

    if (!manga.libraryId) {
      return;
    }

    const path = mangaRoute(manga.librarySourceId ?? manga.sourceId, manga.libraryId);

    if (this.router.url.split('?')[0] !== path) {
      // The canonical route keeps the query (the library origin) of the alias it replaces.
      const tree = this.router.parseUrl(path);

      tree.queryParams = this.router.parseUrl(this.router.url).queryParams;
      void this.router.navigateByUrl(tree, {
        replaceUrl: true,
        ...(this.visit?.state ? { state: this.visit.state } : {}),
      });
    }
  }

  private resetCover() {
    this.coverOperation++;
    this.coverRefreshingState.set(false);
    this.coverErrorState.set('');
    this.coverUpdatedState.set(false);
  }

  private begin() {
    this.invalidate();
    this.busyState.set(true);
    this.errorState.set('');

    return this.operation;
  }

  private current(token: number) {
    return token === this.operation;
  }

  private finish() {
    this.busyState.set(false);
    this.refreshingPartState.set(null);
    this.revalidatingChaptersState.set(false);
  }

  private invalidate() {
    this.operation++;
    this.reads?.abort();
    this.reads = undefined;
    this.finish();
  }
}
