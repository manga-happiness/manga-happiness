import { LucideDownload, LucidePlay, LucideUpload } from '@lucide/angular';
import { ButtonDirective } from '@openng/optimus-ui/button';
import { Popover } from '@openng/optimus-ui/popover';
import { Component, DestroyRef, computed, effect, inject, signal } from '@angular/core';
import { ActivatedRoute, RouterLink } from '@angular/router';
import { TranslatePipe } from '@ngx-translate/core';
import { errorMessage } from '../../../core/api/api-errors.js';
import type { ChapterStatus } from '../../../core/api/chapter-status.models.js';
import { LibraryApi } from '../../../core/api/library-api.js';
import type { LibraryPageResult } from '../../../core/api/library.models.js';
import { PersonalLibraryApi } from '../../../core/api/personal-library-api.js';
import type { PersonalLibrarySort, PersonalLibraryWork } from '../../../core/api/personal-library.models.js';
import { ReadingProgressApi } from '../../../core/api/reading-progress-api.js';
import type { LibraryReading } from '../../../core/api/reading-progress.models.js';
import { AuthSession } from '../../../core/auth/auth-session.js';
import { RuntimeStatus } from '../../../core/runtime-status/runtime-status.js';
import { LibraryCategories } from '../../../core/library/library-categories.js';
import { LibraryEntries } from '../../../core/library/library-entries.js';
import { NsfwPreference } from '../../../core/library/nsfw-preference.js';
import { PersonalCategories } from '../../../core/library/personal-categories.js';
import { mangaOriginParams, mangaRoute } from '../../../core/library/manga-route.js';
import { readerRoute } from '../../../core/reader/reader-route.js';
import { SourceAvailability } from '../../../core/source-availability/source-availability.js';
import { CategoryMultiSelect } from '../../../shared/ui/category-multi-select/category-multi-select.js';
import { ChapterStatusFilter } from '../../../shared/ui/chapter-status-filter/chapter-status-filter.js';
import { LibraryPagination } from '../../../shared/ui/library-pagination/library-pagination.js';
import { MangaCover } from '../../../shared/ui/manga-cover/manga-cover.js';
import { NsfwToggle } from '../../../shared/ui/nsfw-toggle/nsfw-toggle.js';
import { AddServerWorks } from '../add-server-works/add-server-works.js';
import { LibrarySearchField } from '../library-search-field/library-search-field.js';

@Component({
  selector: 'app-library-page',
  imports: [
    ButtonDirective,
    LucideDownload,
    LucidePlay,
    LucideUpload,
    Popover,
    RouterLink,
    TranslatePipe,
    CategoryMultiSelect,
    ChapterStatusFilter,
    MangaCover,
    AddServerWorks,
    LibrarySearchField,
    LibraryPagination,
    NsfwToggle,
  ],
  templateUrl: './library-page.html',
  styleUrl: './library-page.scss',
})
export class LibraryPage {
  private readonly library = inject(LibraryEntries);
  private readonly libraryApi = inject(LibraryApi);
  private readonly personalApi = inject(PersonalLibraryApi);
  private readonly destroyRef = inject(DestroyRef);
  protected readonly personal = inject(ActivatedRoute).snapshot.data['personal'] === true;
  private readonly addQueryState = signal<string | null>(null);
  protected readonly addQuery = this.addQueryState.asReadonly();
  protected readonly canSearchSources = computed(() => this.auth.hasRole('curator'));
  private readonly auth = inject(AuthSession);
  private readonly resultState = signal<LibraryPageResult<PersonalLibraryWork> | null>(null);
  protected readonly result = this.resultState.asReadonly();
  protected readonly categories = inject(LibraryCategories);
  protected readonly personalCategories = inject(PersonalCategories);
  private readonly nsfw = inject(NsfwPreference);
  /** Lists wait for the user's NSFW preference, so the first page already follows it. */
  private readonly nsfwReady = signal(false);
  private readonly criteria = signal({
    query: '',
    categories: [] as readonly string[],
    personalCategories: [] as readonly string[],
    statuses: [] as readonly ChapterStatus[],
    hideNsfw: this.nsfw.hide(),
    sort: 'latest-release' as PersonalLibrarySort,
    page: 1,
  });
  protected readonly filters = this.criteria.asReadonly();
  protected readonly sortChoices = ['latest-release', 'title-asc', 'title-desc'] as const;
  private readonly refresh = signal(0);
  protected readonly availability = inject(SourceAvailability);
  private readonly reading = inject(ReadingProgressApi);
  private readonly libraryReading = signal<ReadonlyMap<string, LibraryReading>>(new Map());
  protected readonly route = mangaRoute;
  /** A work opened from here keeps its origin in the URL so its return and navigation follow it. */
  protected readonly originParams = mangaOriginParams(!this.personal);
  protected readonly readingRoute = readerRoute;
  private readonly pageLoading = signal(true);
  private readonly pageError = signal('');
  private readonly categoriesLoading = signal(true);
  private readonly categoriesError = signal('');
  protected readonly loading = computed(() => this.pageLoading() || this.categoriesLoading());
  protected readonly error = computed(() => this.pageError() || this.categoriesError());
  private readonly readingErrorState = signal('');
  protected readonly readingError = this.readingErrorState.asReadonly();

  constructor() {
    const runtime = inject(RuntimeStatus);
    let lastCriteria: ReturnType<LibraryPage['filters']> | undefined;
    let lastRefresh: number | undefined;

    effect((onCleanup) => {
      const criteria = this.filters();

      if (!this.nsfwReady()) return;

      if (criteria.statuses.length) runtime.chapterStatusRevision();

      const refresh = this.refresh();

      if (this.personal) {
        runtime.updatesRevision();
      } else {
        this.library.entries();
      }

      const keepPage = this.personal && criteria === lastCriteria && refresh === lastRefresh;
      const controller = new AbortController();

      lastCriteria = criteria;
      lastRefresh = refresh;
      onCleanup(() => controller.abort());
      this.pageLoading.set(true);
      this.pageError.set('');
      void this.loadPage(criteria, controller.signal, keepPage);
    });
    effect((onCleanup) => {
      this.refresh();

      if (this.personal) {
        runtime.updatesRevision();
      } else {
        this.library.entries();
      }

      const controller = new AbortController();

      onCleanup(() => controller.abort());
      this.readingErrorState.set('');
      void this.loadReading(controller.signal);
    });
    void this.loadCategories();
    void this.nsfw.load().then((hideNsfw) => {
      if (!this.destroyRef.destroyed) {
        this.criteria.update((criteria) => ({ ...criteria, hideNsfw }));
        this.nsfwReady.set(true);
      }
    });
  }

  protected setText(query: string) {
    this.criteria.update((criteria) => ({ ...criteria, query, page: 1 }));
  }

  protected openAdd(query = '') {
    this.addQueryState.set(query);
  }

  protected closeAdd() {
    this.addQueryState.set(null);
  }

  protected added() {
    this.closeAdd();
    this.refresh.update((value) => value + 1);
  }

  protected clearFilters() {
    this.criteria.update((criteria) => ({
      ...criteria,
      query: '',
      categories: [],
      personalCategories: [],
      statuses: [],
      hideNsfw: this.nsfw.hide(),
      page: 1,
    }));
  }

  protected setSort(event: Event) {
    const sort = this.sortChoices.find((choice) => choice === (event.target as HTMLSelectElement).value);

    if (sort) this.criteria.update((criteria) => ({ ...criteria, sort, page: 1 }));
  }

  protected setHideNsfw(hideNsfw: boolean) {
    this.criteria.update((criteria) => ({ ...criteria, hideNsfw, page: 1 }));
  }

  protected setStatuses(statuses: readonly ChapterStatus[]) {
    this.criteria.update((criteria) => ({ ...criteria, statuses, page: 1 }));
  }

  protected setServerFilter(categories: readonly string[]) {
    this.criteria.update((criteria) => ({ ...criteria, categories, page: 1 }));
  }

  protected setPersonalFilter(personalCategories: readonly string[]) {
    this.criteria.update((criteria) => ({ ...criteria, personalCategories, page: 1 }));
  }

  protected turn(page: number, top: HTMLElement) {
    this.criteria.update((criteria) => ({ ...criteria, page }));
    top.scrollIntoView({ block: 'start' });
  }

  /** The signed-in user's reading summary of a library work, once loaded. */
  protected readingFor(libraryId: string | null | undefined) {
    return libraryId ? this.libraryReading().get(libraryId) : undefined;
  }

  protected retry() {
    if (this.categoriesError()) {
      void this.loadCategories();
    }

    this.refresh.update((value) => value + 1);
  }

  private async loadCategories() {
    this.categoriesLoading.set(true);
    this.categoriesError.set('');

    try {
      await Promise.all([this.categories.reload(), this.personal ? this.personalCategories.reload() : undefined]);
    } catch (error) {
      if (!this.destroyRef.destroyed) {
        this.categoriesError.set(errorMessage(error));
      }
    } finally {
      if (!this.destroyRef.destroyed) {
        this.categoriesLoading.set(false);
      }
    }
  }

  private async loadPage(
    { query, categories, personalCategories, page, statuses, hideNsfw, sort }: ReturnType<LibraryPage['filters']>,
    signal: AbortSignal,
    keepPage: boolean,
  ) {
    try {
      const result = this.personal
        ? await this.personalApi.page(query.trim(), categories, personalCategories, page, signal, statuses, hideNsfw, sort)
        : await this.libraryApi.page(query.trim(), categories, page, signal, statuses, hideNsfw).then((result) => ({
            ...result,
            items: result.items.map((entry) => ({
              libraryId: entry.libraryId ?? entry.id,
              librarySourceId: entry.librarySourceId ?? entry.sourceId,
              title: entry.title,
              coverUrl: entry.coverUrl,
              serverCategoryIds: entry.categories ?? [],
              personalCategoryIds: [],
            })),
          }));

      if (!signal.aborted) {
        if (!keepPage && page > 1 && result.items.length === 0) {
          this.criteria.update((criteria) => ({ ...criteria, page: 1 }));
        } else {
          this.resultState.set(result);
        }
      }
    } catch (error) {
      if (!signal.aborted) {
        this.pageError.set(errorMessage(error));
      }
    } finally {
      if (!signal.aborted) {
        this.pageLoading.set(false);
      }
    }
  }

  private async loadReading(signal: AbortSignal) {
    try {
      const reading = await this.reading.library(signal);

      if (!signal.aborted) {
        this.libraryReading.set(new Map(Object.entries(reading)));
      }
    } catch (error) {
      if (!signal.aborted) {
        this.libraryReading.set(new Map());
        this.readingErrorState.set(errorMessage(error));
      }
    }
  }
}
