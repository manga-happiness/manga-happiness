import { LucideArrowLeft, LucideArrowRight, LucideLoaderCircle, LucideSearchX } from '@lucide/angular';
import { DOCUMENT, Location } from '@angular/common';
import { Component, DestroyRef, Injector, afterNextRender, computed, effect, inject, input, output, untracked } from '@angular/core';
import type { AfterRenderRef, OnInit } from '@angular/core';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { FormsModule } from '@angular/forms';
import { ActivatedRoute, Router, RouterLink } from '@angular/router';
import type { ParamMap } from '@angular/router';
import { TranslatePipe } from '@ngx-translate/core';
import { ButtonModule } from '@openng/optimus-ui/button';
import type { Manga } from '../../../core/api/catalog.models.js';
import { ChapterStatusResults } from '../../../core/library/chapter-status-results.js';
import { SourceAvailability } from '../../../core/source-availability/source-availability.js';
import { SourceText } from '../../../shared/presentation/source-text.js';
import { UiNumber } from '../../../shared/presentation/ui-number.js';
import { CatalogSkeleton } from '../../../shared/ui/catalog-skeleton/catalog-skeleton.js';
import { ChapterStatusFilter } from '../../../shared/ui/chapter-status-filter/chapter-status-filter.js';
import { MangaCover } from '../../../shared/ui/manga-cover/manga-cover.js';
import { NsfwToggle } from '../../../shared/ui/nsfw-toggle/nsfw-toggle.js';
import { withoutNsfw } from '../../../core/library/nsfw-filter.js';
import { RefreshButton } from '../../../shared/ui/refresh-button/refresh-button.js';
import { SourceResultRow } from '../source-result-row/source-result-row.js';
import { CatalogSearch } from '../data-access/catalog-search.js';
import { catalogMangaRoute } from '../catalog-route.js';
import { ALL_SOURCES, RESTORE_SEARCH_STATE, SearchContext, navigationToken, readSearchUrl, searchable } from '../search-context.js';

/**
 * Search screen. An executed search keeps its criteria in the URL, so a reload, browser history
 * or the return from the details page shows it again. The contextual return from the details
 * flow (a one-time in-memory token) also restores the loaded results and scroll position.
 * Menu entries without criteria start clean.
 *
 * With {@link pickerSources} the screen is a picker embedded in a dialog: it searches every one of
 * those sources for {@link pickerQuery} at once, leaves the URL alone and emits the chosen work
 * instead of opening it.
 */
@Component({
  selector: 'app-search-page',
  imports: [
    LucideArrowLeft,
    LucideArrowRight,
    LucideLoaderCircle,
    LucideSearchX,
    TranslatePipe,
    UiNumber,
    SourceText,
    FormsModule,
    ButtonModule,
    MangaCover,
    RefreshButton,
    CatalogSkeleton,
    ChapterStatusFilter,
    NsfwToggle,
    RouterLink,
    SourceResultRow,
  ],
  providers: [CatalogSearch, ChapterStatusResults],
  templateUrl: './search-page.html',
  styleUrl: './search-page.scss',
})
export class SearchPage implements OnInit {
  /** Sources a picker searches; the screen is the routed search page without it. */
  readonly pickerSources = input<readonly string[]>();
  /** Text a picker searches for as soon as it opens. */
  readonly pickerQuery = input('');
  /** Other texts a picker offers; one is searched only when the person chooses it. */
  readonly pickerTerms = input<readonly string[]>([]);
  /** The work chosen in a picker. */
  readonly picked = output<Manga>();
  protected readonly catalog = inject(CatalogSearch);
  protected readonly statusResults = inject(ChapterStatusResults).follow(
    computed(() => this.catalog.results().map((item) => ({ item, lookup: { sourceId: item.sourceId, mangaId: item.id } }))),
    this.catalog.statuses,
  );
  /** The page's results that the NSFW switch leaves visible; the remote page stays as the source sent it. */
  protected readonly shown = computed(() =>
    withoutNsfw(this.statusResults.matches(), this.catalog.hideNsfw(), (manga) => manga.nsfw === true),
  );
  protected readonly hiddenNsfw = computed(() => this.statusResults.matches().length - this.shown().length);
  protected readonly availability = inject(SourceAvailability);
  protected readonly allSources = ALL_SOURCES;
  private readonly router = inject(Router);
  private readonly route = inject(ActivatedRoute);
  private readonly destroyRef = inject(DestroyRef);
  private readonly location = inject(Location);
  private readonly context = inject(SearchContext);
  private readonly injector = inject(Injector);
  private readonly view = inject(DOCUMENT).defaultView;
  private scrollRestore: AfterRenderRef | undefined;

  protected resultHref(manga: Manga): string {
    return this.location.prepareExternalUrl(catalogMangaRoute(manga.sourceId, manga.id));
  }

  protected openResult(manga: Manga, event: MouseEvent) {
    if (event.defaultPrevented || event.button !== 0 || event.ctrlKey || event.metaKey || event.shiftKey || event.altKey) {
      return;
    }

    event.preventDefault();

    if (this.catalog.picker()) {
      this.picked.emit(manga);
    } else if (!this.catalog.busy()) {
      void this.catalog.open(manga);
    }
  }

  constructor() {
    effect(() => {
      const source = this.catalog.source();

      untracked(() => this.catalog.sourceChanged(source));
    });
  }

  ngOnInit() {
    const sources = this.pickerSources();

    if (sources) {
      const query = this.pickerQuery();

      this.catalog.usePicker(sources);
      this.catalog.startVisit({ url: searchable(query) ? { source: ALL_SOURCES, query, page: 1, filters: {} } : undefined });

      return;
    }

    this.route.queryParamMap.pipe(takeUntilDestroyed(this.destroyRef)).subscribe((params) => this.enter(params));
  }

  protected searchTerm(term: string) {
    this.catalog.setQuery(term);
    void this.catalog.search(1);
  }

  private enter(params: ParamMap) {
    // The runner may have come back since the list failed; each visit asks again.
    if (this.availability.sourcesError() || this.availability.someSourcesUnavailable()) {
      void this.availability.retrySources();
    }

    const url = readSearchUrl(params);

    // The search publishing its own criteria in the URL is not a new visit.
    if (this.catalog.ownsUrl(url)) {
      return;
    }

    // The tab can mount after route activation while installed sources are loading.
    const navigation = this.router.currentNavigation() ?? this.router.lastSuccessfulNavigation();
    const token = navigation?.trigger === 'imperative' ? navigationToken(navigation.extras.state, RESTORE_SEARCH_STATE) : undefined;
    const restore = this.context.consume(token);

    if (!restore) {
      this.context.discard();
    }

    this.catalog.startVisit({ source: params.get('source'), restore, url });
    this.scrollRestore?.destroy();
    this.scrollRestore = undefined;

    if (restore) {
      // Runs once after the restored results render; destroyed with the page.
      this.scrollRestore = afterNextRender(() => this.view?.scrollTo(0, restore.scroll), {
        injector: this.injector,
      });
    }
  }
}
