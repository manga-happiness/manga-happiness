import { LucideLoaderCircle } from '@lucide/angular';
import { Component, DestroyRef, inject } from '@angular/core';
import { RouterLink } from '@angular/router';
import { TranslatePipe } from '@ngx-translate/core';
import { ButtonModule } from '@openng/optimus-ui/button';
import { mangaOriginParams, mangaRoute } from '../../../core/library/manga-route.js';
import { RuntimeStatus } from '../../../core/runtime-status/runtime-status.js';
import { SourceAvailability } from '../../../core/source-availability/source-availability.js';
import { UiDate } from '../../../shared/presentation/ui-date.js';
import { UiNumber } from '../../../shared/presentation/ui-number.js';
import { ChapterStatusFilter } from '../../../shared/ui/chapter-status-filter/chapter-status-filter.js';
import { Confirmation } from '../../../shared/ui/confirmation.js';
import { MangaCover } from '../../../shared/ui/manga-cover/manga-cover.js';
import { NsfwToggle } from '../../../shared/ui/nsfw-toggle/nsfw-toggle.js';
import { UpdateErrorsState } from '../data-access/update-errors.js';

/**
 * "Erros na atualização da biblioteca": the works whose latest chapter check failed, grouped by
 * reason, with a new attempt for one or all of them and the cleanup of the list.
 */
@Component({
  selector: 'app-update-errors-page',
  imports: [LucideLoaderCircle, RouterLink, TranslatePipe, ButtonModule, UiDate, UiNumber, ChapterStatusFilter, MangaCover, NsfwToggle],
  providers: [UpdateErrorsState],
  templateUrl: './update-errors-page.html',
  styleUrl: './update-errors-page.scss',
})
export class UpdateErrorsPage {
  protected readonly errors = inject(UpdateErrorsState);
  protected readonly availability = inject(SourceAvailability);
  private readonly confirmation = inject(Confirmation);
  private readonly destroyRef = inject(DestroyRef);

  protected readonly route = mangaRoute;
  protected readonly origin = mangaOriginParams(true);

  constructor() {
    const runtime = inject(RuntimeStatus);

    this.destroyRef.onDestroy(runtime.onLibraryUpdateErrorsChange(() => void this.errors.refresh()));
    // Reading and downloads change which works pass the status filter.
    this.destroyRef.onDestroy(
      runtime.onChapterUpdatesChange(() => {
        if (this.errors.statuses().length) {
          void this.errors.refresh();
        }
      }),
    );
    void this.errors.refresh();
  }

  async clear() {
    const asOf = this.errors.asOf();
    const accepted = await this.confirmation.ask(
      {
        header: 'updateErrors.clearTitle',
        message: 'updateErrors.clearMessage',
        params: { count: this.errors.total() },
        accept: 'updateErrors.clear',
        reject: 'updateErrors.clearReject',
        destructive: true,
      },
      this.destroyRef,
    );

    if (accepted) {
      await this.errors.clear(asOf);
    }
  }
}
