import { Component, computed, inject, input, model } from '@angular/core';
import { FormsModule } from '@angular/forms';
import { TranslatePipe, TranslateService } from '@ngx-translate/core';
import { MultiSelectModule } from '@openng/optimus-ui/multiselect';
import { CHAPTER_STATUSES, type ChapterStatus } from '../../../core/api/chapter-status.models.js';
import { Language } from '../../../core/localization/language.js';
import type { StatusFeedback } from '../../../core/library/chapter-status-results.js';

let next = 0;

@Component({
  selector: 'app-chapter-status-filter',
  imports: [FormsModule, MultiSelectModule, TranslatePipe],
  styleUrl: './chapter-status-filter.scss',
  templateUrl: './chapter-status-filter.html',
})
export class ChapterStatusFilter {
  readonly selected = model<readonly ChapterStatus[]>([]);
  readonly feedback = input<StatusFeedback>();
  readonly labelled = input(false);
  protected readonly labelId = `chapter-status-filter-${++next}`;
  private readonly language = inject(Language);
  private readonly translate = inject(TranslateService);

  protected readonly options = computed(() => {
    this.language.effective();

    return CHAPTER_STATUSES.map((value) => ({ value, label: String(this.translate.instant(`chapterStatus.${value}`)) }));
  });

  protected select(value: readonly ChapterStatus[] | null): void {
    this.selected.set(value ?? []);
  }
}
