import { LucideArrowLeft, LucideArrowRight, LucideBookOpen, LucideExternalLink, LucideLoaderCircle } from '@lucide/angular';
import { NgTemplateOutlet } from '@angular/common';
import { Component, DestroyRef, computed, inject, input, output, signal } from '@angular/core';
import type { OnInit } from '@angular/core';
import { RouterLink } from '@angular/router';
import type { Params } from '@angular/router';
import { TranslatePipe } from '@ngx-translate/core';
import { ButtonModule } from '@openng/optimus-ui/button';
import { DialogModule } from '@openng/optimus-ui/dialog';
import { CatalogApi } from '../../../core/api/catalog-api.js';
import { LibraryApi } from '../../../core/api/library-api.js';
import { errorMessage } from '../../../core/api/api-errors.js';
import type { Details, Manga, Source } from '../../../core/api/catalog.models.js';
import { LibraryEntries } from '../../../core/library/library-entries.js';
import { savedMangaRoute } from '../../../core/library/manga-route.js';
import { RuntimeStatus } from '../../../core/runtime-status/runtime-status.js';
import { SourceAvailability } from '../../../core/source-availability/source-availability.js';
import { UiNumber } from '../../../shared/presentation/ui-number.js';
import { MangaCover } from '../../../shared/ui/manga-cover/manga-cover.js';
import { catalogMangaRoute } from '../../catalog/catalog-route.js';
import { SearchPage } from '../../catalog/search-page/search-page.js';

/**
 * Explicit migration of a library work to another installed source, in a dialog of two steps: the
 * global search of the eligible sources for the work's title, then the confirmation of the chosen
 * result with its source, its chapter count, links to both works here and on their source sites,
 * and whether the downloads are kept. Closing the dialog
 * cancels every search still running or waiting; going back keeps the results.
 */
@Component({
  selector: 'app-library-migration',
  imports: [
    LucideArrowLeft,
    LucideArrowRight,
    LucideBookOpen,
    LucideExternalLink,
    LucideLoaderCircle,
    NgTemplateOutlet,
    RouterLink,
    TranslatePipe,
    ButtonModule,
    DialogModule,
    UiNumber,
    MangaCover,
    SearchPage,
  ],
  templateUrl: './library-migration.html',
  styleUrl: './library-migration.scss',
})
export class LibraryMigration implements OnInit {
  private readonly api = inject(LibraryApi);
  private readonly catalog = inject(CatalogApi);
  private readonly library = inject(LibraryEntries);
  private readonly runtime = inject(RuntimeStatus);
  private readonly availability = inject(SourceAvailability);
  private readonly destroyRef = inject(DestroyRef);
  readonly data = input.required<Details>();
  /** Query parameters that keep the library the work page was opened from. */
  readonly originParams = input<Params>({});
  readonly confirmed = output<Details>();
  readonly cancelled = output<void>();
  private readonly targetState = signal<Source[] | null>(null);
  private readonly selectedState = signal<Manga | null>(null);
  private readonly chaptersState = signal<number | null>(null);
  private readonly detailsUrlState = signal<string | null>(null);
  private readonly chaptersErrorState = signal('');
  private readonly errorState = signal('');
  private readonly confirmingState = signal(false);
  private readonly keepDownloadsState = signal(true);
  private readonly useSourceTitleState = signal(true);
  /** The eligible sources, null while they load. */
  protected readonly targets = this.targetState.asReadonly();
  protected readonly targetIds = computed(() => this.targetState()?.map((source) => source.id) ?? []);
  /** The search starts once the eligible and the available sources are known. */
  protected readonly searchReady = computed(() => this.targetState() !== null && this.availability.managementReady());
  protected readonly selected = this.selectedState.asReadonly();
  protected readonly chapters = this.chaptersState.asReadonly();
  protected readonly chaptersError = this.chaptersErrorState.asReadonly();
  protected readonly error = this.errorState.asReadonly();
  protected readonly confirming = this.confirmingState.asReadonly();
  protected readonly keepDownloads = this.keepDownloadsState.asReadonly();
  protected readonly useSourceTitle = this.useSourceTitleState.asReadonly();
  /** The work as it is now: the "from" side of the confirmation. */
  protected readonly current = computed(() => {
    const { manga, chapters } = this.data();

    return { manga, chapters: chapters.length, unknownSource: manga.sourceId === 'unknown' };
  });
  protected readonly currentRoute = computed(() => savedMangaRoute(this.data().manga));
  /** The chosen result's page, which redirects to its library page when the work is already saved. */
  protected readonly targetRoute = computed(() => {
    const manga = this.selectedState();

    return manga && catalogMangaRoute(manga.sourceId, manga.id);
  });
  /** The chosen work on its source's site; some sources give the address only in the details. */
  protected readonly targetUrl = computed(() => this.selectedState()?.url ?? this.detailsUrlState());
  /** Each choice of a result; a late chapter count of an earlier choice is ignored. */
  private choice = 0;
  private reads: AbortController | undefined;

  constructor() {
    this.destroyRef.onDestroy(() => this.reads?.abort());
  }

  ngOnInit() {
    void this.loadTargets();
  }

  protected sourceName(id: string) {
    return this.targetState()?.find((source) => source.id === id)?.name ?? this.availability.sourceName(id);
  }

  /** Second step: the chosen result, whose chapter count is read from its details. */
  protected choose(manga: Manga) {
    this.selectedState.set(manga);
    this.keepDownloadsState.set(true);
    this.useSourceTitleState.set(true);
    this.errorState.set('');
    void this.loadChapters(manga);
  }

  protected retryChapters() {
    const manga = this.selectedState();

    if (manga) {
      void this.loadChapters(manga);
    }
  }

  protected setKeepDownloads(event: Event) {
    this.keepDownloadsState.set((event.target as HTMLInputElement).checked);
  }

  protected setUseSourceTitle(event: Event) {
    this.useSourceTitleState.set((event.target as HTMLInputElement).checked);
  }

  /** Back to the search with its results; the pending chapter count is dropped. */
  protected back() {
    this.choice++;
    this.reads?.abort();
    this.selectedState.set(null);
    this.chaptersState.set(null);
    this.chaptersErrorState.set('');
    this.errorState.set('');
  }

  protected async confirm() {
    const manga = this.selectedState();

    if (!manga || this.confirmingState()) {
      return;
    }

    this.confirmingState.set(true);
    this.errorState.set('');

    try {
      const work = this.data().manga;
      const result = await this.api.confirmMigration(work.libraryId!, work.bindingRevision!, manga.sourceId, manga.id, {
        keepDownloads: this.keepDownloadsState(),
        useSourceTitle: this.useSourceTitleState(),
      });

      if (this.destroyRef.destroyed) {
        return;
      }

      this.confirmed.emit(result);
      await this.library.reload();
      await this.runtime.refresh();
    } catch (error) {
      if (!this.destroyRef.destroyed) {
        this.errorState.set(errorMessage(error));
      }
    } finally {
      if (!this.destroyRef.destroyed) {
        this.confirmingState.set(false);
      }
    }
  }

  protected close() {
    if (!this.confirmingState()) {
      this.cancelled.emit();
    }
  }

  private async loadTargets() {
    try {
      const targets = await this.api.migrationTargets(this.data().manga.libraryId!);

      if (!this.destroyRef.destroyed) {
        this.targetState.set(targets);
      }
    } catch (error) {
      if (!this.destroyRef.destroyed) {
        this.errorState.set(errorMessage(error));
        this.targetState.set([]);
      }
    }
  }

  private async loadChapters(manga: Manga) {
    const choice = ++this.choice;

    this.reads?.abort();
    const reads = (this.reads = new AbortController());

    this.detailsUrlState.set(null);
    this.chaptersState.set(null);
    this.chaptersErrorState.set('');

    try {
      const details = await this.catalog.details(manga.sourceId, manga.id, false, 'ALL', reads.signal);

      if (choice === this.choice) {
        this.detailsUrlState.set(details.manga.url);
        this.chaptersState.set(details.chapters.length);
      }
    } catch (error) {
      if (choice === this.choice && !reads.signal.aborted) {
        this.chaptersErrorState.set(errorMessage(error));
      }
    }
  }
}
