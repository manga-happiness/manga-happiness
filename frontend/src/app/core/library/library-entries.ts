import { DestroyRef, Injectable, inject, signal } from '@angular/core';
import { LibraryApi } from '../api/library-api.js';
import { AuthSession } from '../auth/auth-session.js';
import type { Details, Manga } from '../api/catalog.models.js';

/**
 * Read-only projection of the durable library shared by search, library and manga pages.
 * Writes go through explicit operations so pages never mutate the list directly.
 */
@Injectable({ providedIn: 'root' })
export class LibraryEntries {
  private readonly api = inject(LibraryApi);
  private readonly state = signal<Manga[]>([]);
  private query = 0;
  private generation = 0;
  readonly entries = this.state.asReadonly();

  constructor() {
    const stop = inject(AuthSession, { optional: true })?.onAuthorizationChange(() => {
      this.generation++;
      this.query++;
      this.state.set([]);
    });

    if (stop) {
      inject(DestroyRef).onDestroy(stop);
    }
  }

  /** Reloads the list; an older response never replaces a newer one. */
  async reload(): Promise<Manga[]> {
    const query = ++this.query;
    const entries = await this.api.entries();

    if (query === this.query) {
      this.state.set(entries);
    }

    return this.state();
  }

  async add(sourceId: string, mangaId: string): Promise<Details> {
    const generation = this.generation;
    const saved = await this.api.add(sourceId, mangaId);

    if (generation === this.generation) {
      this.query++;
      this.state.update((entries) => [...entries.filter((entry) => entry.sourceId !== sourceId || entry.id !== mangaId), saved.manga]);
    }

    return saved;
  }

  async remove(libraryId: string): Promise<void> {
    const generation = this.generation;

    await this.api.remove(libraryId);

    if (generation === this.generation) {
      this.query++;
      this.state.update((entries) => entries.filter((entry) => entry.libraryId !== libraryId));
    }
  }
}
