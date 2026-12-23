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
import { initialChoices, keepableCover, type MigrationChoices } from './migration-choices.js';

/** One value the work can take from its new source, as the confirmation shows it. */
interface MigrationOption {
  readonly id: keyof MigrationChoices;
  readonly label: string;
  readonly checked: boolean;
  readonly disabled?: boolean;
  readonly help: string;
  readonly params?: Readonly<Record<string, string>>;
  /** Why the choice starts, or stays, as it is. */
  readonly reason: string | null;
  /** The new source has nothing to give for a checked choice. */
  readonly warning: string | null;
}

/**
 * Explicit migration of a library work to another installed source, in a dialog of two steps: the
 * global search of the eligible sources for the work's title, then the confirmation of the chosen
 * result with its source, its chapter count, links to both works here and on their source sites,
 * which of the name, the cover and the description come from the new source, and whether the
 * downloads are kept. Closing the dialog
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
  /** The chosen result's details, which the migration reads again: its chapters and the values it would bring. */
  private readonly detailsState = signal<Details | null>(null);
  private readonly chaptersErrorState = signal('');
  private readonly errorState = signal('');
  private readonly confirmingState = signal(false);
  private readonly keepDownloadsState = signal(true);
  private readonly choicesState = signal<MigrationChoices>(initialChoices(null));
  /** The eligible sources, null while they load. */
  protected readonly targets = this.targetState.asReadonly();
  protected readonly targetIds = computed(() => this.targetState()?.map((source) => source.id) ?? []);
  /** The search starts once the eligible and the available sources are known. */
  protected readonly searchReady = computed(() => this.targetState() !== null && this.availability.managementReady());
  protected readonly selected = this.selectedState.asReadonly();
  protected readonly chapters = computed(() => this.detailsState()?.chapters.length ?? null);
  protected readonly chaptersError = this.chaptersErrorState.asReadonly();
  protected readonly error = this.errorState.asReadonly();
  protected readonly confirming = this.confirmingState.asReadonly();
  protected readonly keepDownloads = this.keepDownloadsState.asReadonly();
  /** The work as the new source gives it: from its details once they are read, from the search result before. */
  protected readonly target = computed(() => this.detailsState()?.manga ?? this.selectedState());
  /** The names the search can use besides the one the work shows. */
  protected readonly otherNames = computed(() => this.data().alternativeTitles ?? []);
  /** The three independent choices of what comes from the new source, with what each one changes. */
  protected readonly choices = computed<MigrationOption[]>(() => {
    const target = this.target();
    const metadata = this.data().metadata;
    const values = this.choicesState();
    const read = this.detailsState() !== null;
    const kept = (chosen: boolean | undefined) => (chosen ? 'migration.chosenByPerson' : null);

    return [
      {
        id: 'title',
        label: 'migration.useSourceTitle',
        checked: values.title,
        help: values.title ? 'migration.useSourceTitleOn' : 'migration.useSourceTitleOff',
        params: { title: (values.title ? target?.title : this.data().manga.title) ?? '' },
        reason: kept(metadata?.titleChosen),
        warning: null,
      },
      {
        id: 'cover',
        label: 'migration.useSourceCover',
        checked: values.cover,
        disabled: !keepableCover(metadata),
        help: values.cover ? 'migration.useSourceCoverOn' : 'migration.useSourceCoverOff',
        reason: keepableCover(metadata) ? kept(metadata?.coverChosen) : 'migration.noStoredCover',
        warning: values.cover && read && !target?.coverUrl ? 'migration.noSourceCover' : null,
      },
      {
        id: 'description',
        label: 'migration.useSourceDescription',
        checked: values.description,
        help: values.description ? 'migration.useSourceDescriptionOn' : 'migration.useSourceDescriptionOff',
        reason: kept(metadata?.descriptionChosen),
        warning: values.description && read && !target?.description ? 'migration.noSourceDescription' : null,
      },
    ];
  });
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
  protected readonly targetUrl = computed(() => this.selectedState()?.url ?? this.detailsState()?.manga.url ?? null);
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
    this.choicesState.set(initialChoices(this.data().metadata));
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

  protected setChoice(id: keyof MigrationChoices, event: Event) {
    const checked = (event.target as HTMLInputElement).checked;

    this.choicesState.update((choices) => ({ ...choices, [id]: checked }));
  }

  /** Back to the search with its results; the pending chapter count is dropped. */
  protected back() {
    this.choice++;
    this.reads?.abort();
    this.selectedState.set(null);
    this.detailsState.set(null);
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
        useSourceTitle: this.choicesState().title,
        useSourceCover: this.choicesState().cover,
        useSourceDescription: this.choicesState().description,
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

    this.detailsState.set(null);
    this.chaptersErrorState.set('');

    try {
      const details = await this.catalog.details(manga.sourceId, manga.id, false, 'ALL', reads.signal);

      if (choice === this.choice) {
        this.detailsState.set(details);
      }
    } catch (error) {
      if (choice === this.choice && !reads.signal.aborted) {
        this.chaptersErrorState.set(errorMessage(error));
      }
    }
  }
}
