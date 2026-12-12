import { Injectable, computed, inject, signal } from '@angular/core';
import { CategoriesApi } from '../api/categories-api.js';
import type { Category } from '../api/categories.models.js';
import { AuthSession } from '../auth/auth-session.js';

/**
 * The shared list of categories, read by the library filter, the work page and the automation
 * screen. Writes go through explicit operations; an older response never replaces a newer one.
 */
@Injectable({ providedIn: 'root' })
export class LibraryCategories {
  protected readonly personal: boolean = false;
  private readonly api = inject(CategoriesApi);
  private readonly state = signal<Category[]>([]);
  private readonly loadedState = signal(false);
  private query = 0;
  private session = 0;
  readonly categories = this.state.asReadonly();
  readonly loaded = this.loadedState.asReadonly();
  readonly byId = computed(() => new Map(this.state().map((category) => [category.id, category])));

  constructor() {
    inject(AuthSession, { optional: true })?.onSessionEnd(() => {
      this.query++;
      this.session++;
      this.state.set([]);
      this.loadedState.set(false);
    });
  }

  async reload(): Promise<Category[]> {
    const query = ++this.query;
    const categories = await this.api.list(this.personal);

    if (query === this.query) {
      this.state.set(sorted(categories));
      this.loadedState.set(true);
    }

    return this.state();
  }

  async create(name: string): Promise<Category> {
    const session = this.session;
    const created = await this.api.create(name.trim(), this.personal);

    if (session === this.session) {
      this.query++;
      this.state.update((categories) => sorted([...categories, created]));
    }

    return created;
  }

  async rename(id: string, name: string): Promise<Category> {
    const session = this.session;
    const renamed = await this.api.rename(id, name.trim(), this.personal);

    if (session === this.session) {
      this.query++;
      this.state.update((categories) => sorted(categories.map((category) => (category.id === id ? renamed : category))));
    }

    return renamed;
  }

  async remove(id: string): Promise<void> {
    const session = this.session;

    await this.api.remove(id, this.personal);

    if (session === this.session) {
      this.query++;
      this.state.update((categories) => categories.filter((category) => category.id !== id));
    }
  }

  /** Replaces the categories of a library work and resolves the saved list. */
  async assign(libraryId: string, categoryIds: string[]): Promise<string[]> {
    return (await this.api.assign(libraryId, categoryIds, this.personal)).categoryIds;
  }
}

function sorted(categories: Category[]): Category[] {
  return categories.toSorted((a, b) => a.name.localeCompare(b.name, undefined, { sensitivity: 'base' }));
}
