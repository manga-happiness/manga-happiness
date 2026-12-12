import { LucideArrowLeft } from '@lucide/angular';
import { Component, computed, inject } from '@angular/core';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { ActivatedRoute, Router } from '@angular/router';
import { TranslatePipe } from '@ngx-translate/core';
import { ButtonModule } from '@openng/optimus-ui/button';
import { AuthSession } from '../../../core/auth/auth-session.js';
import { CatalogEntry } from '../data-access/catalog-entry.js';
import { ChapterDownloads } from '../manga-details/chapter-downloads.js';
import { MangaDetails } from '../manga-details/manga-details.js';
import { RESTORE_SEARCH_STATE, SEARCH_CONTEXT_STATE, SearchContext, navigationToken, searchQueryParams } from '../search-context.js';

/**
 * Dedicated page of an unsaved catalog manga (`/search/{sourceId}/{mangaId}`), presented like a
 * library entry. Saved manga are redirected to their canonical library route.
 */
@Component({
  selector: 'app-catalog-manga-page',
  imports: [LucideArrowLeft, TranslatePipe, ButtonModule, MangaDetails],
  providers: [CatalogEntry, ChapterDownloads],
  templateUrl: './catalog-manga-page.html',
  styleUrl: './catalog-manga-page.scss',
})
export class CatalogMangaPage {
  protected readonly entry = inject(CatalogEntry);
  protected readonly downloads = inject(ChapterDownloads);
  private readonly auth = inject(AuthSession);
  /** Hide curator actions if the signed-in role changes while the details are open. */
  protected readonly curator = computed(() => this.auth.hasRole('curator'));
  private readonly router = inject(Router);
  private readonly context = inject(SearchContext);
  private searchToken: string | undefined;
  private source = '';

  constructor() {
    inject(ActivatedRoute)
      .paramMap.pipe(takeUntilDestroyed())
      .subscribe((params) => {
        const state = this.router.currentNavigation()?.extras.state;

        this.searchToken = navigationToken(state, SEARCH_CONTEXT_STATE);
        this.source = params.get('sourceId') ?? '';
        const started = this.entry.open({
          source: this.source,
          id: params.get('mangaId') ?? '',
          state: this.searchToken ? { [SEARCH_CONTEXT_STATE]: this.searchToken } : undefined,
        });

        if (started) {
          this.downloads.reset();
        }
      });
  }

  /** Contextual return: restores the originating search only while its context is available. */
  protected back() {
    const token = this.searchToken;
    const snapshot = this.context.peek(token);

    if (snapshot) {
      void this.router.navigate(['/sources/search'], {
        queryParams: searchQueryParams(snapshot),
        state: { [RESTORE_SEARCH_STATE]: token },
      });
    } else {
      void this.router.navigate(['/sources/search'], {
        queryParams: this.source ? { source: this.source } : {},
      });
    }
  }
}
