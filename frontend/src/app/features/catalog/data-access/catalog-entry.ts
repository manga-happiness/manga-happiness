import { DestroyRef, Injectable, inject, signal } from '@angular/core';
import { Router } from '@angular/router';
import { CatalogApi } from '../../../core/api/catalog-api.js';
import { errorMessage } from '../../../core/api/api-errors.js';
import type { Details, Manga, RefreshPart } from '../../../core/api/catalog.models.js';
import { LibraryEntries } from '../../../core/library/library-entries.js';
import { LibraryApi } from '../../../core/api/library-api.js';
import { savedMangaRoute } from '../../../core/library/manga-route.js';

export interface CatalogVisit {
  source: string;
  id: string;
  /** Navigation state carried to the library page when the manga is (or becomes) saved. */
  state?: Record<string, unknown> | undefined;
}

/**
 * State of the dedicated catalog manga page for the current route identity. A saved manga is
 * replaced by its canonical library route; late responses of an earlier identity are ignored.
 */
@Injectable()
export class CatalogEntry {
  private readonly api = inject(CatalogApi);
  private readonly library = inject(LibraryEntries);
  private readonly libraryApi = inject(LibraryApi);
  private readonly router = inject(Router);

  private readonly dataState = signal<Details | null>(null);
  private readonly busyState = signal(false);
  private readonly refreshingPartState = signal<RefreshPart | null>(null);
  private readonly errorState = signal('');
  private readonly updatedState = signal(false);

  readonly data = this.dataState.asReadonly();
  readonly busy = this.busyState.asReadonly();
  readonly refreshingPart = this.refreshingPartState.asReadonly();
  readonly error = this.errorState.asReadonly();
  readonly updated = this.updatedState.asReadonly();

  private visit: CatalogVisit | undefined;
  private operation = 0;
  private reads: AbortController | undefined;

  constructor() {
    inject(DestroyRef).onDestroy(() => this.invalidate());
  }

  /** Starts a visit for a route identity; returns false when it is the visit already shown. */
  open(visit: CatalogVisit): boolean {
    const shown = this.visit;

    this.visit = visit;

    if (shown && shown.source === visit.source && shown.id === visit.id) {
      return false;
    }

    this.invalidate();
    this.dataState.set(null);
    this.errorState.set('');
    this.updatedState.set(false);
    void this.load();

    return true;
  }

  async load() {
    const visit = this.visit;

    if (!visit) {
      return;
    }

    const { token, signal } = this.begin();

    try {
      const saved = await this.libraryApi.findBinding(visit.source, visit.id, signal);

      if (!this.current(token)) {
        return;
      }

      if (saved) {
        await this.navigateToSaved(saved, true);

        return;
      }

      const details = await this.api.details(visit.source, visit.id, false, 'ALL', signal);

      if (this.current(token)) {
        this.dataState.set(details);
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

  async refresh(part: RefreshPart) {
    const manga = this.dataState()?.manga;

    if (!manga || this.busyState()) {
      return;
    }

    const { token, signal } = this.begin();

    this.refreshingPartState.set(part);
    this.updatedState.set(false);

    try {
      const details = await this.api.details(manga.sourceId, manga.id, true, part, signal);

      if (!this.current(token)) {
        return;
      }

      this.dataState.set(details);
      this.updatedState.set(true);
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

  async add() {
    const manga = this.dataState()?.manga;

    if (!manga || this.busyState()) {
      return;
    }

    const { token } = this.begin();

    try {
      const saved = await this.library.add(manga.sourceId, manga.id);

      if (this.current(token)) {
        await this.navigateToSaved(saved.manga, true);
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

  private async navigateToSaved(manga: Manga, replaceUrl: boolean) {
    await this.router.navigateByUrl(savedMangaRoute(manga), {
      replaceUrl,
      ...(this.visit?.state ? { state: this.visit.state } : {}),
    });
  }

  private begin() {
    this.invalidate();
    const reads = (this.reads = new AbortController());

    this.busyState.set(true);
    this.errorState.set('');

    return { token: this.operation, signal: reads.signal };
  }

  private current(token: number) {
    return token === this.operation;
  }

  private finish() {
    this.busyState.set(false);
    this.refreshingPartState.set(null);
  }

  private invalidate() {
    this.operation++;
    this.reads?.abort();
    this.reads = undefined;
    this.finish();
  }
}
