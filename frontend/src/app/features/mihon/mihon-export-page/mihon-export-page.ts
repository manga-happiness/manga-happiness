import { ChapterStatusResults } from '../../../core/library/chapter-status-results.js';
import { ChapterStatusFilter } from '../../../shared/ui/chapter-status-filter/chapter-status-filter.js';
import { LucideDownload } from '@lucide/angular';
import { Component, DestroyRef, computed, inject, signal } from '@angular/core';
import { RouterLink } from '@angular/router';
import { TranslatePipe } from '@ngx-translate/core';
import { errorMessage } from '../../../core/api/api-errors.js';
import { MihonApi } from '../../../core/api/mihon-api.js';
import type { MihonExportItem } from '../../../core/api/mihon.models.js';
import { UiNumber } from '../../../shared/presentation/ui-number.js';

/**
 * Exports the caller's own collection as a Mihon backup. Before the download, the works that cannot
 * go into the file are listed with the reason; the file is generated for the signed-in account only.
 */
@Component({
  selector: 'app-mihon-export-page',
  imports: [LucideDownload, RouterLink, TranslatePipe, UiNumber, ChapterStatusFilter],
  templateUrl: './mihon-export-page.html',
  styleUrl: './mihon-export-page.scss',
})
export class MihonExportPage {
  protected readonly api = inject(MihonApi);
  private readonly itemsState = signal<readonly MihonExportItem[] | null>(null);
  protected readonly items = this.itemsState.asReadonly();
  private readonly errorState = signal<string | null>(null);
  protected readonly error = this.errorState.asReadonly();
  protected readonly exportable = computed(() => (this.itemsState() ?? []).filter((item) => item.exportable));
  protected readonly excluded = computed(() => (this.itemsState() ?? []).filter((item) => !item.exportable));
  protected readonly statuses = inject(ChapterStatusResults).list(this.excluded, (item) => ({ libraryId: item.libraryId }));
  protected readonly omittedChapters = computed(() => this.exportable().reduce((sum, item) => sum + item.chaptersOmitted, 0));

  constructor() {
    const controller = new AbortController();

    inject(DestroyRef).onDestroy(() => controller.abort());
    void this.api
      .exportPreview(controller.signal)
      .then((items) => this.itemsState.set(items))
      .catch((error: unknown) => {
        if (!controller.signal.aborted) this.errorState.set(errorMessage(error));
      });
  }
}
