import { CdkDrag, CdkDragHandle, CdkDropList, type CdkDragDrop } from '@angular/cdk/drag-drop';
import {
  LucideArrowDown,
  LucideArrowUp,
  LucideGripVertical,
  LucideInbox,
  LucideLoaderCircle,
  LucidePause,
  LucidePlay,
  LucidePlus,
  LucideRotateCcw,
  LucideTrash2,
  LucideX,
} from '@lucide/angular';
import { Component, DestroyRef, computed, effect, inject } from '@angular/core';
import { toSignal } from '@angular/core/rxjs-interop';
import { ActivatedRoute, Router, RouterLink } from '@angular/router';
import { TranslatePipe } from '@ngx-translate/core';
import { ButtonModule } from '@openng/optimus-ui/button';
import { Paginator } from '@openng/optimus-ui/paginator';
import { TabsModule } from '@openng/optimus-ui/tabs';
import { TooltipModule } from '@openng/optimus-ui/tooltip';
import type { PaginatorState } from '@openng/optimus-ui/types/paginator';
import { map } from 'rxjs';
import type { ImportBatch, ImportOutcome } from '../../../core/api/chapter-import.models.js';
import { IMPORT_HISTORY_SIZES } from '../../../core/api/chapter-import.models.js';
import { Language } from '../../../core/localization/language.js';
import { UiBytes } from '../../../shared/presentation/ui-bytes.js';
import { UiDate } from '../../../shared/presentation/ui-date.js';
import { UiNumber } from '../../../shared/presentation/ui-number.js';
import { Confirmation } from '../../../shared/ui/confirmation.js';
import { ImportList, queueMove } from '../data-access/import-list.js';
import { outcomeKey, reasonKey, stateKey } from '../data-access/import-texts.js';

export type ImportTab = 'queue' | 'history' | 'drafts';

export const IMPORT_TABS: readonly ImportTab[] = ['queue', 'history', 'drafts'];

const OUTCOME_ORDER: readonly ImportOutcome[] = ['IMPORTED', 'SKIPPED', 'INVALID', 'FAILED', 'CANCELLED'];

/** The outcomes whose reasons the history spells out: why items failed, were invalid or were skipped. */
const EXPLAINED: ReadonlySet<ImportOutcome> = new Set(['FAILED', 'INVALID', 'SKIPPED']);

export interface OutcomeCount {
  outcome: ImportOutcome;
  count: number;
  /** The typed reasons of the outcome, most frequent first; only for failed, invalid and skipped items. */
  reasons: { code: string; count: number }[];
}

/** The outcomes of a finished import with their counts and reasons, in a fixed order; empty ones are left out. */
export function outcomeCounts(batch: ImportBatch): OutcomeCount[] {
  return OUTCOME_ORDER.map((outcome) => ({
    outcome,
    count: batch.outcomes[outcome] ?? 0,
    reasons: EXPLAINED.has(outcome)
      ? Object.entries(batch.reasons?.[outcome] ?? {})
          .map(([code, count]) => ({ code, count }))
          .sort((left, right) => right.count - left.count || left.code.localeCompare(right.code))
      : [],
  })).filter((entry) => entry.count > 0);
}

/**
 * The chapter imports of the server, in three tabs: the queue in the order it applies them (the
 * import being applied first and fixed there, the others moved by dragging or by **Subir** and
 * **Descer**), the history newest finished first, and the caller's drafts with the space they
 * take. The tab stays in the address (`?tab=`); `highlight` marks an import just put in the queue.
 */
@Component({
  selector: 'app-import-list-page',
  imports: [
    CdkDrag,
    CdkDragHandle,
    CdkDropList,
    LucideArrowDown,
    LucideArrowUp,
    LucideGripVertical,
    LucideInbox,
    LucideLoaderCircle,
    LucidePause,
    LucidePlay,
    LucidePlus,
    LucideRotateCcw,
    LucideTrash2,
    LucideX,
    RouterLink,
    TranslatePipe,
    ButtonModule,
    Paginator,
    TabsModule,
    TooltipModule,
    UiBytes,
    UiDate,
    UiNumber,
  ],
  providers: [ImportList],
  templateUrl: './import-list-page.html',
  styleUrl: './import-list-page.scss',
})
export class ImportListPage {
  protected readonly list = inject(ImportList);
  protected readonly language = inject(Language);
  private readonly confirmation = inject(Confirmation);
  private readonly destroyRef = inject(DestroyRef);
  private readonly router = inject(Router);
  private readonly query = toSignal(inject(ActivatedRoute).queryParamMap.pipe(map((params) => params)));

  protected readonly tabs = IMPORT_TABS;
  protected readonly pageSizes = [...IMPORT_HISTORY_SIZES];
  /** The history shows its paginator only when it has more than the smallest page. */
  protected readonly smallestPage = IMPORT_HISTORY_SIZES[0];
  protected readonly tab = computed<ImportTab>(() => {
    const value = this.query()?.get('tab');

    return (IMPORT_TABS as readonly string[]).includes(value ?? '') ? (value as ImportTab) : 'queue';
  });
  protected readonly highlight = computed(() => this.query()?.get('highlight') ?? null);
  protected readonly draftCount = computed(() => this.list.drafts()?.drafts.length ?? 0);
  /** How many imports each tab holds, shown in its title. */
  protected readonly tabCounts = computed<Record<ImportTab, number>>(() => ({
    queue: this.list.queue().length,
    history: this.list.history()?.total ?? 0,
    drafts: this.draftCount(),
  }));
  protected readonly historyTotal = computed(() => this.list.history()?.total ?? 0);
  protected readonly state = stateKey;
  protected readonly outcome = outcomeKey;
  protected readonly reason = reasonKey;
  protected readonly outcomes = outcomeCounts;

  constructor() {
    void this.list.reload();
    // The highlight shows once: leaving the queue tab drops it from the address.
    effect(() => {
      if (this.highlight() && this.tab() !== 'queue') {
        void this.router.navigate([], { queryParams: { highlight: null }, queryParamsHandling: 'merge', replaceUrl: true });
      }
    });
  }

  protected chooseTab(value: string | number | undefined) {
    if (typeof value === 'string' && value !== this.tab()) {
      void this.router.navigate([], { queryParams: { tab: value, highlight: null }, queryParamsHandling: 'merge' });
    }
  }

  protected changePage(state: PaginatorState) {
    this.list.choosePage((state.page ?? 0) + 1, state.rows ?? this.list.size());
  }

  protected drop(event: CdkDragDrop<readonly ImportBatch[]>) {
    const move = queueMove(this.list.queue(), event.previousIndex, event.currentIndex);

    if (move) {
      void this.list.move(move);
    }
  }

  /** Moves the import at [index] one place up or down; never above the import being applied. */
  protected step(index: number, by: -1 | 1) {
    const move = queueMove(this.list.queue(), index, index + by);

    if (move) {
      void this.list.move(move);
    }
  }

  protected canMoveUp(index: number) {
    const order = this.list.queue();

    return index > 0 && !order[index]?.running && !order[index - 1]?.running;
  }

  protected canMoveDown(index: number) {
    const order = this.list.queue();

    return index < order.length - 1 && !order[index]?.running;
  }

  /** The name of an import in lists: the works it goes into, or its item count when none is assigned. */
  protected label(batch: ImportBatch) {
    return batch.titles.join(', ');
  }

  protected async cancel(batch: ImportBatch) {
    const accepted = await this.confirmation.ask(
      {
        header: 'imports.list.cancelTitle',
        message: 'imports.list.cancelMessage',
        accept: 'imports.list.cancel',
        reject: 'imports.list.keep',
        destructive: true,
      },
      this.destroyRef,
    );

    if (accepted) {
      await this.list.cancel(batch.id);
    }
  }

  protected async cancelAll() {
    const accepted = await this.confirmation.ask(
      {
        header: 'imports.list.cancelAllTitle',
        message: 'imports.list.cancelAllMessage',
        params: { count: this.list.queue().length },
        accept: 'imports.list.cancelAll',
        reject: 'imports.list.keep',
        destructive: true,
      },
      this.destroyRef,
    );

    if (accepted) {
      await this.list.changeAll('cancel');
    }
  }

  protected async clearHistory() {
    const accepted = await this.confirmation.ask(
      {
        header: 'imports.list.clearHistoryTitle',
        message: 'imports.list.clearHistoryMessage',
        params: { count: this.historyTotal() },
        accept: 'imports.list.clearHistory',
        reject: 'imports.list.keepHistory',
        destructive: true,
      },
      this.destroyRef,
    );

    if (accepted) {
      await this.list.clearHistory();
    }
  }

  protected async discard(batch: ImportBatch) {
    const accepted = await this.confirmation.ask(
      {
        header: 'imports.discardTitle',
        message: 'imports.discardMessage',
        accept: 'imports.discardAccept',
        reject: 'imports.cancel',
        destructive: true,
      },
      this.destroyRef,
    );

    if (accepted) {
      await this.list.discard(batch.id);
    }
  }
}
