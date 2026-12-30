import {
  LucideArrowRight,
  LucideBookOpen,
  LucideCircleAlert,
  LucideDownload,
  LucideInbox,
  LucideRotateCcw,
  LucideTrash2,
} from '@lucide/angular';
import { Component, DestroyRef, computed, inject } from '@angular/core';
import { RouterLink } from '@angular/router';
import { TranslatePipe } from '@ngx-translate/core';
import { ButtonModule } from '@openng/optimus-ui/button';
import { Paginator } from '@openng/optimus-ui/paginator';
import { TooltipModule } from '@openng/optimus-ui/tooltip';
import type { PaginatorState } from '@openng/optimus-ui/types/paginator';
import { errorCodeMessage } from '../../../core/api/api-errors.js';
import { Language } from '../../../core/localization/language.js';
import type { Job, JobAction } from '../../../core/api/downloads.models.js';
import { JOB_ORIGINS } from '../../../core/api/downloads.models.js';
import { jobTerminal } from '../../../core/api/downloads.models.js';
import { mangaRoute } from '../../../core/library/manga-route.js';
import { readerRoute } from '../../../core/reader/reader-route.js';
import { RuntimeStatus } from '../../../core/runtime-status/runtime-status.js';
import { ChapterStatusFilter } from '../../../shared/ui/chapter-status-filter/chapter-status-filter.js';
import { NsfwToggle } from '../../../shared/ui/nsfw-toggle/nsfw-toggle.js';
import { SourceAvailability } from '../../../core/source-availability/source-availability.js';
import { statusLabel } from '../../../shared/presentation/status-label.js';
import { UiDate } from '../../../shared/presentation/ui-date.js';
import { UiNumber } from '../../../shared/presentation/ui-number.js';
import { Confirmation } from '../../../shared/ui/confirmation.js';
import { MangaCover } from '../../../shared/ui/manga-cover/manga-cover.js';
import { DownloadHistory, HISTORY_PAGE_SIZES, canRedo, originChoice } from '../data-access/download-history.js';

/**
 * The download queue and its history, paginated in server order. Unfinished jobs move live; finished ones can be downloaded again or
 * removed from the history, which never touches the downloaded chapters.
 */
@Component({
  selector: 'app-downloads-page',
  imports: [
    LucideArrowRight,
    LucideBookOpen,
    LucideCircleAlert,
    LucideDownload,
    LucideInbox,
    LucideRotateCcw,
    LucideTrash2,
    TranslatePipe,
    UiDate,
    UiNumber,
    RouterLink,
    ButtonModule,
    MangaCover,
    ChapterStatusFilter,
    NsfwToggle,
    Paginator,
    TooltipModule,
  ],
  providers: [DownloadHistory],
  templateUrl: './downloads-page.html',
  styleUrl: './downloads-page.scss',
})
export class DownloadsPage {
  private readonly confirmation = inject(Confirmation);
  private readonly destroyRef = inject(DestroyRef);
  protected readonly history = inject(DownloadHistory);
  protected readonly runtime = inject(RuntimeStatus);
  protected readonly availability = inject(SourceAvailability);
  protected readonly language = inject(Language);
  protected readonly route = mangaRoute;
  protected readonly label = statusLabel;
  protected readonly origins = JOB_ORIGINS;
  protected readonly pageSizes = [...HISTORY_PAGE_SIZES];
  protected readonly unfinished = computed(() => this.runtime.snapshot().jobs.length);
  protected readonly canPauseAll = computed(() => this.runtime.snapshot().jobs.some((job) => job.status !== 'PAUSED'));

  /** Every job of the queue and its history, whatever the filter. */
  protected readonly queueSize = computed(() => {
    const history = this.history.history();

    return history ? history.unfinished + history.finished : this.runtime.snapshot().jobs.length;
  });
  /** Pagination stays visible while a smaller page size would split the list. */
  protected readonly paginated = computed(() => (this.history.history()?.total ?? 0) > HISTORY_PAGE_SIZES[0]);

  constructor() {
    void this.runtime.refresh();
  }

  /** Completed downloads whose downloaded chapter still exists open in the reader by chapter identity. */
  protected readable(job: Job) {
    return job.status.startsWith('COMPLETED') && !job.outputRemoved;
  }

  protected reader(job: Job) {
    return readerRoute({ sourceId: job.sourceId, mangaId: job.mangaId, chapterId: job.chapterId });
  }

  /** What the failure means, when its code has an explanation; the code itself always shows. */
  protected failureReason(job: Job) {
    const reason = errorCodeMessage(job.errorCode);

    return reason === 'errors.generic' ? null : reason;
  }

  protected terminal(job: Job) {
    return jobTerminal(job.status);
  }

  protected pausable(job: Job) {
    return !jobTerminal(job.status) && job.status !== 'PAUSED';
  }

  protected redoable(job: Job) {
    return canRedo(job, this.runtime.snapshot().jobs);
  }

  protected preparing(job: Job) {
    return (
      !job.status.startsWith('COMPLETED') &&
      (job.status === 'PROCESSING' || (job.sourcePageCount > 0 && job.completedPages >= job.sourcePageCount))
    );
  }

  protected preparationText(job: Job) {
    if (job.status === 'PAUSED') {
      return 'downloads.preparationPaused';
    }

    if (job.status === 'FAILED') {
      return 'downloads.preparationFailed';
    }

    if (job.status === 'CANCELLED') {
      return 'downloads.preparationCancelled';
    }

    if (job.status !== 'PROCESSING') {
      return 'downloads.preparationWaiting';
    }

    return job.saveAsCbz ? 'downloads.preparingCbz' : 'downloads.preparingFolder';
  }

  protected chooseOrigin(event: Event) {
    this.history.chooseOrigin(originChoice((event.target as HTMLSelectElement).value, JOB_ORIGINS));
  }

  protected changePage(state: PaginatorState) {
    this.history.choosePage((state.page ?? 0) + 1, state.rows ?? this.history.size());
  }

  protected action(job: Job, action: JobAction) {
    return this.history.action(job, action);
  }

  protected toggleAll() {
    return this.history.actionAll(this.canPauseAll() ? 'pause' : 'resume');
  }

  protected async stopAll() {
    const accepted = await this.confirmation.ask(
      {
        header: 'downloads.stopAll',
        message: 'downloads.stopAllConsequence',
        accept: 'downloads.stopAll',
        reject: 'downloads.keepDownloading',
        destructive: true,
      },
      this.destroyRef,
    );

    if (accepted) await this.history.actionAll('cancel');
  }

  /** Removes a finished job from the history at once: its downloaded chapter stays, so nothing is lost. */
  protected remove(job: Job) {
    return this.history.remove(job);
  }

  /** Clears every finished job after the confirmation, which says how many go. */
  protected async clear() {
    const finished = this.history.history()?.finished ?? 0;

    if (!finished || this.history.busy()) {
      return;
    }

    this.history.clearError();
    const accepted = await this.confirmation.ask(
      {
        header: 'downloads.clearHistoryTitle',
        message: 'downloads.clearHistoryConsequence',
        params: { count: finished },
        accept: 'downloads.clearHistory',
        reject: 'downloads.keepHistory',
        destructive: true,
      },
      this.destroyRef,
    );

    if (accepted) {
      await this.history.clear();
    }
  }
}
