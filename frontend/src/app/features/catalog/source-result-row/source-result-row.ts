import { LucideArrowRight, LucideChevronLeft, LucideChevronRight } from '@lucide/angular';
import { Location } from '@angular/common';
import { Component, DestroyRef, ElementRef, afterNextRender, computed, inject, input, output, signal, viewChild } from '@angular/core';
import { RouterLink } from '@angular/router';
import { TranslatePipe } from '@ngx-translate/core';
import { AuthSession } from '../../../core/auth/auth-session.js';
import type { Manga } from '../../../core/api/catalog.models.js';
import type { ChapterStatus } from '../../../core/api/chapter-status.models.js';
import { ChapterStatusResults } from '../../../core/library/chapter-status-results.js';
import { UiDate } from '../../../shared/presentation/ui-date.js';
import { UiNumber } from '../../../shared/presentation/ui-number.js';
import { CatalogSkeleton } from '../../../shared/ui/catalog-skeleton/catalog-skeleton.js';
import { MangaCover } from '../../../shared/ui/manga-cover/manga-cover.js';
import { RefreshButton } from '../../../shared/ui/refresh-button/refresh-button.js';
import { catalogMangaRoute } from '../catalog-route.js';
import type { SearchGroup } from '../data-access/catalog-search.js';
import { withoutNsfw } from '../../../core/library/nsfw-filter.js';

/** Card width and gap of `.strip` (see the SCSS); used to fit whole cards in the row. */
const CARD_WIDTH = 170;
const CARD_GAP = 16;

/** Request to change the source page of a row. */
export interface RowPage {
  page: number;
  /** Shows the last items of the new page (paging back). */
  atEnd: boolean;
}

/**
 * One source of a global search: a fixed-height row with its own loading, failure, empty state,
 * pagination and refresh. The row shows as many whole cards as fit its width; its arrows page
 * through the loaded items and then through the source pages. The row never changes height, so
 * its state changes do not move the rows below it.
 */
@Component({
  selector: 'app-source-result-row',
  imports: [
    LucideArrowRight,
    LucideChevronLeft,
    LucideChevronRight,
    TranslatePipe,
    UiDate,
    UiNumber,
    RouterLink,
    CatalogSkeleton,
    MangaCover,
    RefreshButton,
  ],
  templateUrl: './source-result-row.html',
  providers: [ChapterStatusResults],
  styleUrl: './source-result-row.scss',
})
export class SourceResultRow {
  private readonly auth = inject(AuthSession);
  private readonly location = inject(Location);
  /** Links to interventions and sources are for curators only. */
  protected readonly curator = computed(() => this.auth.hasRole('curator'));
  readonly group = input.required<SearchGroup>();
  readonly statuses = input<readonly ChapterStatus[]>([]);
  /** Hides results whose effective classification is NSFW; the loaded items stay as the source sent them. */
  readonly hideNsfw = input(false);
  protected readonly statusResults = inject(ChapterStatusResults).follow(
    computed(() => this.group().items.map((item) => ({ item, lookup: { sourceId: item.sourceId, mangaId: item.id } }))),
    this.statuses,
  );
  protected readonly items = computed(() => withoutNsfw(this.statusResults.matches(), this.hideNsfw(), (manga) => manga.nsfw === true));
  protected readonly hiddenNsfw = computed(() => this.statusResults.matches().length - this.items().length);
  readonly opened = output<{ manga: Manga; event: MouseEvent }>();
  readonly paged = output<RowPage>();
  readonly retried = output<void>();
  readonly refreshed = output<void>();
  /** Index of the first visible item after paging inside the loaded items. */
  readonly moved = output<number>();

  private readonly body = viewChild.required<ElementRef<HTMLElement>>('body');
  private readonly width = signal(0);

  /** Whole cards that fit the row (at least one). */
  protected readonly perPage = computed(() => Math.max(1, Math.floor((this.width() + CARD_GAP) / (CARD_WIDTH + CARD_GAP))));
  /** First visible item: the remembered offset aligned to a slice and kept inside the items. */
  protected readonly start = computed(() => {
    const size = this.perPage();
    const last = Math.max(0, Math.ceil(this.items().length / size) - 1) * size;

    return Math.min(Math.floor(this.group().offset / size) * size, last);
  });
  protected readonly visible = computed(() => this.items().slice(this.start(), this.start() + this.perPage()));
  protected readonly end = computed(() => this.start() + this.visible().length);
  protected readonly canPrevious = computed(() => this.start() > 0 || this.group().page > 1);
  protected readonly canNext = computed(() => this.end() < this.items().length || this.group().hasNext);

  protected resultHref(manga: Manga): string {
    return this.location.prepareExternalUrl(catalogMangaRoute(manga.sourceId, manga.id));
  }

  constructor() {
    const destroyRef = inject(DestroyRef);

    afterNextRender(() => {
      const element = this.body().nativeElement;

      this.width.set(element.clientWidth);

      if (typeof ResizeObserver === 'undefined') {
        return;
      }

      const observer = new ResizeObserver(() => this.width.set(element.clientWidth));

      observer.observe(element);
      destroyRef.onDestroy(() => observer.disconnect());
    });
  }

  protected previous() {
    const group = this.group();

    if (this.start() > 0) {
      this.moved.emit(Math.max(0, this.start() - this.perPage()));
    } else if (group.page > 1) {
      this.paged.emit({ page: group.page - 1, atEnd: true });
    }
  }

  protected next() {
    const group = this.group();

    if (this.end() < this.items().length) {
      this.moved.emit(this.end());
    } else if (group.hasNext) {
      this.paged.emit({ page: group.page + 1, atEnd: false });
    }
  }
}
