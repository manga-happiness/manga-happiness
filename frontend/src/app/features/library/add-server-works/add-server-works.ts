import { LucideExternalLink, LucideLoaderCircle } from '@lucide/angular';
import { Component, DestroyRef, ElementRef, computed, effect, inject, input, output, signal, viewChild } from '@angular/core';
import type { OnInit } from '@angular/core';
import { RouterLink } from '@angular/router';
import { TranslatePipe } from '@ngx-translate/core';
import { ButtonModule } from '@openng/optimus-ui/button';
import { DialogModule } from '@openng/optimus-ui/dialog';
import { SkeletonModule } from '@openng/optimus-ui/skeleton';
import { TableModule } from '@openng/optimus-ui/table';
import { errorMessage } from '../../../core/api/api-errors.js';
import { PersonalLibraryApi } from '../../../core/api/personal-library-api.js';
import type { EligibleLibraryPage, EligibleLibraryWork } from '../../../core/api/personal-library.models.js';
import { AuthSession } from '../../../core/auth/auth-session.js';
import { LibraryCategories } from '../../../core/library/library-categories.js';
import { NsfwPreference } from '../../../core/library/nsfw-preference.js';
import { mangaRoute } from '../../../core/library/manga-route.js';
import { SourceAvailability } from '../../../core/source-availability/source-availability.js';
import { CategoryMultiSelect } from '../../../shared/ui/category-multi-select/category-multi-select.js';
import { ChapterStatusFilter } from '../../../shared/ui/chapter-status-filter/chapter-status-filter.js';
import { LibraryPagination } from '../../../shared/ui/library-pagination/library-pagination.js';
import { MangaCover } from '../../../shared/ui/manga-cover/manga-cover.js';
import { NsfwToggle } from '../../../shared/ui/nsfw-toggle/nsfw-toggle.js';
import { LibrarySearchField } from '../library-search-field/library-search-field.js';

@Component({
  imports: [
    ButtonModule,
    CategoryMultiSelect,
    ChapterStatusFilter,
    DialogModule,
    LibraryPagination,
    LibrarySearchField,
    LucideExternalLink,
    LucideLoaderCircle,
    MangaCover,
    NsfwToggle,
    RouterLink,
    SkeletonModule,
    TableModule,
    TranslatePipe,
  ],
  selector: 'app-add-server-works',
  styleUrl: './add-server-works.scss',
  templateUrl: './add-server-works.html',
})
export class AddServerWorks implements OnInit {
  readonly initialQuery = input('');
  readonly added = output<void>();
  readonly cancelled = output<void>();
  private readonly api = inject(PersonalLibraryApi);
  private readonly runtime = inject(RuntimeStatus);
  private readonly auth = inject(AuthSession);
  private readonly destroyRef = inject(DestroyRef);
  protected readonly categories = inject(LibraryCategories).categories;
  protected readonly availability = inject(SourceAvailability);
  private readonly nsfw = inject(NsfwPreference);
  private readonly nsfwReady = signal(false);
  private readonly criteria = signal({
    query: '',
    categoryIds: [] as readonly string[],
    statuses: [] as readonly ChapterStatus[],
    hideNsfw: this.nsfw.hide(),
    page: 1,
  });
  protected readonly filters = this.criteria.asReadonly();
  protected readonly hasFilters = computed(
    () => !!this.filters().query.trim() || this.filters().categoryIds.length > 0 || this.filters().statuses.length > 0,
  );
  private readonly selection = signal<EligibleLibraryWork[]>([]);
  protected readonly selected = this.selection.asReadonly();
  protected readonly selectedIds = computed(() => new Set(this.selected().map((work) => work.libraryId)));
  private readonly result = signal<EligibleLibraryPage | null>(null);
  private readonly resultArea = viewChild<ElementRef<HTMLDivElement>>('resultArea');
  protected readonly results = this.result.asReadonly();
  protected readonly emptyServer = computed(() => !this.hasFilters() && this.results()?.serverEmpty && this.auth.hasRole('curator'));
  protected readonly route = mangaRoute;
  private readonly skeletonRows = [0, 1, 2, 3, 4];
  protected readonly rows = computed<(EligibleLibraryWork | number)[]>(() =>
    this.loading() ? this.skeletonRows : (this.results()?.items ?? []),
  );
  private readonly loadingState = signal(true);
  protected readonly loading = this.loadingState.asReadonly();
  private readonly loadErrorState = signal('');
  protected readonly loadError = this.loadErrorState.asReadonly();
  private readonly submitErrorState = signal('');
  protected readonly submitError = this.submitErrorState.asReadonly();
  private readonly savingState = signal(false);
  protected readonly saving = this.savingState.asReadonly();

  constructor() {
    effect((onCleanup) => {
      const { query, categoryIds, page, statuses, hideNsfw } = this.filters();

      if (!this.nsfwReady()) return;

      if (statuses.length) this.runtime.chapterStatusRevision();
      const request = new AbortController();

      onCleanup(() => request.abort());
      this.loadingState.set(true);
      this.loadErrorState.set('');
      void this.load(query, categoryIds, page, request.signal, statuses, hideNsfw);
    });
    void this.nsfw.load().then((hideNsfw) => {
      if (!this.destroyRef.destroyed) {
        this.criteria.update((value) => ({ ...value, hideNsfw }));
        this.nsfwReady.set(true);
      }
    });
  }

  ngOnInit() {
    this.search(this.initialQuery());
  }

  protected filterNsfw(hideNsfw: boolean) {
    this.criteria.update((value) => ({ ...value, hideNsfw, page: 1 }));
  }

  protected search(query: string) {
    this.criteria.update((value) => ({ ...value, query, page: 1 }));
  }

  protected filter(categoryIds: readonly string[]) {
    this.criteria.update((value) => ({ ...value, categoryIds, page: 1 }));
  }

  protected turn(page: number) {
    this.criteria.update((value) => ({ ...value, page }));
  }

  protected filterStatuses(statuses: readonly ChapterStatus[]) {
    this.criteria.update((value) => ({ ...value, statuses, page: 1 }));
  }

  protected setVisibleSelection(works: EligibleLibraryWork[]) {
    const visible = new Set(this.results()?.items.map((work) => work.libraryId));

    this.setSelection([
      ...this.selected().filter((work) => !visible.has(work.libraryId)),
      ...works.filter((work) => visible.has(work.libraryId)),
    ]);
  }

  protected retry() {
    this.criteria.update((value) => ({ ...value }));
  }

  protected toggle(work: EligibleLibraryWork, checked: boolean) {
    const prior = this.selected();

    this.setSelection(checked ? [...prior, work] : prior.filter((selected) => selected.libraryId !== work.libraryId));
  }

  protected setSelection(works: EligibleLibraryWork[]) {
    this.selection.set(works);
    this.submitErrorState.set('');
  }

  protected close() {
    if (!this.saving()) {
      this.cancelled.emit();
    }
  }

  protected async add() {
    if (this.saving() || !this.selected().length) {
      return;
    }

    this.savingState.set(true);
    this.submitErrorState.set('');

    try {
      await this.api.add([...this.selectedIds()]);

      if (!this.destroyRef.destroyed) {
        this.added.emit();
      }
    } catch (error) {
      if (!this.destroyRef.destroyed) {
        this.submitErrorState.set(errorMessage(error));
        this.retry();
      }
    } finally {
      if (!this.destroyRef.destroyed) {
        this.savingState.set(false);
      }
    }
  }

  private async load(
    query: string,
    categories: readonly string[],
    page: number,
    signal: AbortSignal,
    statuses: readonly ChapterStatus[],
    hideNsfw: boolean,
  ) {
    try {
      const result = await this.api.eligible(query.trim(), categories, page, signal, statuses, hideNsfw);

      if (!signal.aborted) {
        this.result.set(result);
        this.resultArea()?.nativeElement.scrollTo({ top: 0, behavior: 'instant' });
      }
    } catch (error) {
      if (!signal.aborted) {
        this.loadErrorState.set(errorMessage(error));
      }
    } finally {
      if (!signal.aborted) {
        this.loadingState.set(false);
      }
    }
  }
}
import type { ChapterStatus } from '../../../core/api/chapter-status.models.js';
import { RuntimeStatus } from '../../../core/runtime-status/runtime-status.js';
