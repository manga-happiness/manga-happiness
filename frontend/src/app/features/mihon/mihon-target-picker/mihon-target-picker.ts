import { ChapterStatusResults } from '../../../core/library/chapter-status-results.js';
import { ChapterStatusFilter } from '../../../shared/ui/chapter-status-filter/chapter-status-filter.js';
import { withoutNsfw } from '../../../core/library/nsfw-filter.js';
import { NsfwPreference } from '../../../core/library/nsfw-preference.js';
import { NsfwToggle } from '../../../shared/ui/nsfw-toggle/nsfw-toggle.js';
import { LucideExternalLink, LucideLoaderCircle } from '@lucide/angular';
import { Component, computed, DestroyRef, inject, input, output, signal } from '@angular/core';
import { FormsModule } from '@angular/forms';
import { TranslatePipe } from '@ngx-translate/core';
import { ButtonModule } from '@openng/optimus-ui/button';
import { errorMessage } from '../../../core/api/api-errors.js';
import { CatalogApi } from '../../../core/api/catalog-api.js';
import type { Source } from '../../../core/api/catalog.models.js';
import { MihonApi } from '../../../core/api/mihon-api.js';
import type { MihonKind, MihonSource, MihonTargetChoice } from '../../../core/api/mihon.models.js';
import { MangaCover } from '../../../shared/ui/manga-cover/manga-cover.js';
import { initialMihonSource } from '../data-access/mihon-source-selection.js';

let nextPicker = 0;

interface Candidate {
  key: string;
  title: string;
  detail: string;
  choice: MihonTargetChoice;
  nsfw: boolean;
  coverUrl: string | null;
  url: string | null;
}

/**
 * Finds another destination for a backup work: the personal import searches only works already in
 * the server catalog; the server import also searches an installed source. Searches never send
 * blank text and a late answer never replaces a newer one.
 */
@Component({
  selector: 'app-mihon-target-picker',
  imports: [LucideExternalLink, LucideLoaderCircle, FormsModule, TranslatePipe, ButtonModule, ChapterStatusFilter, NsfwToggle, MangaCover],
  templateUrl: './mihon-target-picker.html',
  styleUrl: './mihon-target-picker.scss',
})
export class MihonTargetPicker {
  private readonly mihon = inject(MihonApi);
  private readonly catalog = inject(CatalogApi);
  readonly kind = input.required<MihonKind>();
  readonly title = input('');
  readonly originalSource = input<MihonSource>();
  readonly chosen = output<MihonTargetChoice>();
  readonly cancelled = output<void>();
  protected readonly id = `mihon-picker-${++nextPicker}`;
  protected query = '';
  protected source = '';
  private readonly sourcesState = signal<readonly Source[]>([]);
  protected readonly sources = this.sourcesState.asReadonly();
  private readonly loadingSourcesState = signal(true);
  protected readonly loadingSources = this.loadingSourcesState.asReadonly();
  private readonly resultsState = signal<readonly Candidate[] | null>(null);
  protected readonly results = this.resultsState.asReadonly();
  protected readonly statuses = inject(ChapterStatusResults).list(
    computed(() => this.results() ?? []),
    (item) => item.choice,
  );
  protected readonly nsfw = inject(NsfwPreference).listToggle();
  /** The suggestions the status filter and the NSFW switch leave visible. */
  protected readonly shown = computed(() => withoutNsfw(this.statuses.matches(), this.nsfw.hide(), (item) => item.nsfw));
  private readonly searchingState = signal(false);
  protected readonly searching = this.searchingState.asReadonly();
  private readonly errorState = signal<string | null>(null);
  protected readonly error = this.errorState.asReadonly();
  private token = 0;
  private controller: AbortController | undefined;

  constructor() {
    const destroy = inject(DestroyRef);

    destroy.onDestroy(() => this.controller?.abort());
    queueMicrotask(() => {
      if (destroy.destroyed) return;
      this.query = this.title();

      void this.catalog
        .sources()
        .then((sources) => {
          if (destroy.destroyed) return;
          this.sourcesState.set(sources);
          this.source = initialMihonSource(sources, this.originalSource(), this.kind() === 'personal');
        })
        .catch((error: unknown) => {
          if (!destroy.destroyed) this.errorState.set(errorMessage(error));
        })
        .finally(() => {
          if (!destroy.destroyed) this.loadingSourcesState.set(false);
        });
    });
  }

  protected async search() {
    const text = this.query.trim();

    if (this.loadingSources() || !text || (this.kind() === 'server' && !this.source)) return;
    const token = ++this.token;

    this.controller?.abort();
    this.controller = new AbortController();
    this.searchingState.set(true);
    this.errorState.set(null);

    try {
      const found: Candidate[] =
        this.kind() === 'personal'
          ? (await this.mihon.catalog(text, this.source, this.controller.signal)).map((work) => ({
              key: work.libraryId,
              title: work.title,
              detail: work.sourceId,
              choice: { libraryId: work.libraryId },
              nsfw: work.nsfw === true,
              coverUrl: work.coverUrl,
              url: work.url,
            }))
          : (await this.catalog.search(this.source, text, 1, {}, false, this.controller.signal)).items.map((manga) => ({
              key: `${manga.sourceId}:${manga.id}`,
              title: manga.title,
              detail: manga.sourceId,
              choice: manga.libraryId ? { libraryId: manga.libraryId } : { sourceId: manga.sourceId, mangaId: manga.id },
              nsfw: manga.nsfw === true,
              coverUrl: manga.coverUrl,
              url: manga.url,
            }));

      if (token === this.token) this.resultsState.set(found);
    } catch (error) {
      if (token === this.token && !this.controller.signal.aborted) this.errorState.set(errorMessage(error));
    } finally {
      if (token === this.token) this.searchingState.set(false);
    }
  }
}
