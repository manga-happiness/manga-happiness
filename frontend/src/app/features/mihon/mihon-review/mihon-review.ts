import { ChapterStatusResults } from '../../../core/library/chapter-status-results.js';
import { ChapterStatusFilter } from '../../../shared/ui/chapter-status-filter/chapter-status-filter.js';
import { Component, computed, inject, input, signal } from '@angular/core';
import { TranslatePipe } from '@ngx-translate/core';
import type { MihonKind, MihonTargetChoice, MihonWork } from '../../../core/api/mihon.models.js';
import { UiNumber } from '../../../shared/presentation/ui-number.js';
import { MihonImportSession } from '../data-access/mihon-import-session.js';
import { MihonTargetPicker } from '../mihon-target-picker/mihon-target-picker.js';

type ReviewFilter = 'all' | 'pending' | 'matched' | 'skipped';

/**
 * The works of the backup in review: their state and reason, the destination found or chosen, and
 * per work the choice of another destination, skipping it and (personal import) leaving out a
 * tracker link. Titles come from the backup as they are.
 */
@Component({
  selector: 'app-mihon-review',
  imports: [TranslatePipe, UiNumber, MihonTargetPicker, ChapterStatusFilter],
  templateUrl: './mihon-review.html',
  styleUrl: './mihon-review.scss',
})
export class MihonReview {
  protected readonly imports = inject(MihonImportSession);
  readonly kind = input.required<MihonKind>();
  private readonly filterState = signal<ReviewFilter>('all');
  protected readonly filter = this.filterState.asReadonly();
  private readonly pickingState = signal<number | null>(null);
  protected readonly picking = this.pickingState.asReadonly();
  protected readonly filters: readonly ReviewFilter[] = ['all', 'pending', 'matched', 'skipped'];
  protected readonly sourceNames = computed(
    () => new Map((this.imports.session()?.sources ?? []).map((source) => [source.upstreamId, source.name || source.upstreamId])),
  );
  protected readonly works = computed(() => {
    const works = this.imports.session()?.works ?? [];

    switch (this.filterState()) {
      case 'pending':
        return works.filter((work) => work.state === 'PENDING');
      case 'matched':
        return works.filter((work) => work.state === 'MATCHED');
      case 'skipped':
        return works.filter((work) => work.state === 'SKIPPED');
      default:
        return works;
    }
  });
  protected readonly statuses = inject(ChapterStatusResults).list(this.works, (work) => work.target);
  protected readonly visibleWorks = computed(() => new Set(this.statuses.matches()));
  protected readonly counts = computed(() => {
    const works = this.imports.session()?.works ?? [];

    return {
      all: works.length,
      pending: works.filter((work) => work.state === 'PENDING').length,
      matched: works.filter((work) => work.state === 'MATCHED').length,
      skipped: works.filter((work) => work.state === 'SKIPPED').length,
    };
  });

  protected setFilter(value: string) {
    this.filterState.set(this.filters.includes(value as ReviewFilter) ? (value as ReviewFilter) : 'all');
  }

  protected openPicker(work: MihonWork) {
    this.pickingState.set(work.key);
  }

  protected closePicker() {
    this.pickingState.set(null);
  }

  protected async choose(work: MihonWork, target: MihonTargetChoice) {
    await this.imports.choose(work, target);

    if (!this.imports.error()) this.pickingState.set(null);
  }
}
