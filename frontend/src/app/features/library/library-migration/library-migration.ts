import { ChapterStatusResults } from '../../../core/library/chapter-status-results.js';
import { ChapterStatusFilter } from '../../../shared/ui/chapter-status-filter/chapter-status-filter.js';
import { withoutNsfw } from '../../../core/library/nsfw-filter.js';
import { NsfwPreference } from '../../../core/library/nsfw-preference.js';
import { NsfwToggle } from '../../../shared/ui/nsfw-toggle/nsfw-toggle.js';
import { LucideArrowLeft, LucideArrowRight } from '@lucide/angular';
import { Component, DestroyRef, computed, inject, input, output, signal } from '@angular/core';
import type { OnInit } from '@angular/core';
import { FormsModule } from '@angular/forms';
import { RouterLink } from '@angular/router';
import { TranslatePipe } from '@ngx-translate/core';
import { LibraryApi } from '../../../core/api/library-api.js';
import { errorMessage } from '../../../core/api/api-errors.js';
import type { Details, Source } from '../../../core/api/catalog.models.js';
import type { MigrationChoice } from '../../../core/api/library.models.js';
import { LibraryEntries } from '../../../core/library/library-entries.js';
import { RuntimeStatus } from '../../../core/runtime-status/runtime-status.js';
import { UiNumber } from '../../../shared/presentation/ui-number.js';

interface Results {
  items: MigrationChoice[];
  loading: boolean;
  error: string;
  page: number;
  hasNext: boolean;
}

/**
 * Explicit migration of a library entry to another installed source. Searches are cancellable
 * per source and guarded by a generation; leaving the panel cancels pending searches.
 */
@Component({
  selector: 'app-library-migration',
  imports: [LucideArrowLeft, LucideArrowRight, FormsModule, RouterLink, TranslatePipe, UiNumber, ChapterStatusFilter, NsfwToggle],
  templateUrl: './library-migration.html',
  styleUrl: './library-migration.scss',
})
export class LibraryMigration implements OnInit {
  private readonly api = inject(LibraryApi);
  private readonly library = inject(LibraryEntries);
  private readonly runtime = inject(RuntimeStatus);
  readonly data = input.required<Details>();
  readonly confirmed = output<Details>();
  readonly cancelled = output<void>();
  protected readonly query = signal('');
  protected readonly targets = signal<Source[]>([]);
  protected readonly results = signal<Record<string, Results>>({});
  protected readonly statuses = inject(ChapterStatusResults).list(
    computed(() => Object.values(this.results()).flatMap((result) => result.items)),
    (item) => ({ sourceId: item.manga.sourceId, mangaId: item.manga.id }),
  );
  protected readonly matchingChoices = computed(() => new Set(this.statuses.matches()));
  protected readonly selected = signal<MigrationChoice | null>(null);
  protected readonly nsfw = inject(NsfwPreference).listToggle();
  protected readonly error = signal('');
  protected readonly loadingTargets = signal(true);
  protected readonly searching = signal(false);
  protected readonly confirming = signal(false);
  private readonly requests = new Map<string, string>();
  private generation = 0;

  constructor() {
    inject(DestroyRef).onDestroy(() => {
      void this.cancelSearches();
    });
  }

  ngOnInit() {
    void this.loadTargets();
  }

  private async loadTargets() {
    this.query.set(this.data().manga.title);

    try {
      this.targets.set(await this.api.migrationTargets(this.data().manga.libraryId!));
    } catch (error) {
      this.error.set(errorMessage(error));
    } finally {
      this.loadingTargets.set(false);
    }
  }

  protected sourceName(id: string) {
    return this.targets().find((s) => s.id === id)?.name ?? id;
  }

  protected async cancelSearches() {
    this.generation++;
    const requests = [...this.requests.values()];

    this.requests.clear();
    this.searching.set(false);
    this.results.update((values) =>
      Object.fromEntries(
        Object.entries(values).map(([id, result]) => [
          id,
          {
            ...result,
            loading: false,
            ...(result.loading ? { error: 'lifecycleErrors.CANCELLED' } : {}),
          },
        ]),
      ),
    );
    await Promise.all(
      requests.map(async (id) => {
        try {
          await this.api.cancelMigrationSearch(id);
        } catch (error) {
          this.error.set(errorMessage(error));
        }
      }),
    );
  }

  /** Blank text never reaches the migration search. */
  protected visibleChoices(choices: readonly MigrationChoice[]) {
    const matching = this.matchingChoices();
    const selected = this.selected();

    return withoutNsfw(
      choices.filter((choice) => matching.has(choice)),
      this.nsfw.hide(),
      (choice) => choice.manga.nsfw === true,
      (choice) => choice === selected,
    );
  }

  protected readonly canSearch = computed(() => this.query().trim().length > 0);

  protected async searchAll() {
    if (!this.canSearch()) {
      return;
    }

    await this.cancelSearches();
    this.error.set('');
    this.selected.set(null);
    await Promise.all(this.targets().map((source) => this.searchSource(source, 1)));
  }

  protected async searchSource(source: Source, page: number) {
    if (!this.canSearch()) {
      return;
    }

    const prior = this.requests.get(source.id);

    if (prior) {
      try {
        await this.api.cancelMigrationSearch(prior);
      } catch (error) {
        this.error.set(errorMessage(error));

        return;
      }
    }

    const request = crypto.randomUUID();
    const generation = this.generation;

    this.requests.set(source.id, request);
    this.searching.set(true);
    this.results.update((values) => ({
      ...values,
      [source.id]: { items: [], loading: true, error: '', page, hasNext: false },
    }));

    try {
      const data = this.data().manga;
      const result = await this.api.migrationSearch(data.libraryId!, data.bindingRevision!, source.id, this.query(), page, request);

      if (generation === this.generation && this.requests.get(source.id) === request) {
        this.results.update((values) => ({
          ...values,
          [source.id]: {
            items: result.choices,
            loading: false,
            error: '',
            page: result.page,
            hasNext: result.hasNextPage,
          },
        }));
      }
    } catch (error) {
      if (generation === this.generation && this.requests.get(source.id) === request) {
        this.results.update((values) => ({
          ...values,
          [source.id]: {
            items: [],
            loading: false,
            error: errorMessage(error),
            page,
            hasNext: false,
          },
        }));
      }
    } finally {
      if (this.requests.get(source.id) === request) {
        this.requests.delete(source.id);
      }

      this.searching.set(this.requests.size > 0);
    }
  }

  protected async confirm() {
    const choice = this.selected();

    if (!choice || this.confirming()) {
      return;
    }

    this.confirming.set(true);
    this.error.set('');

    try {
      const data = this.data().manga;
      const result = await this.api.confirmMigration(data.libraryId!, data.bindingRevision!, choice.id);

      this.confirmed.emit(result);
      await this.library.reload();
      await this.runtime.refresh();
    } catch (error) {
      this.error.set(errorMessage(error));
    } finally {
      this.confirming.set(false);
    }
  }

  protected async close() {
    await this.cancelSearches();
    this.cancelled.emit();
  }
}
