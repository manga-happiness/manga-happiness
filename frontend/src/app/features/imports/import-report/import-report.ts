import { Component, computed, inject } from '@angular/core';
import { TranslatePipe } from '@ngx-translate/core';
import type { ImportItem, ImportOutcome } from '../../../core/api/chapter-import.models.js';
import { UiNumber } from '../../../shared/presentation/ui-number.js';
import { ChapterImportSession } from '../data-access/chapter-import-session.js';
import { outcomeKey, reasonKey } from '../data-access/import-texts.js';

export const OUTCOMES: readonly ImportOutcome[] = ['IMPORTED', 'SKIPPED', 'INVALID', 'FAILED', 'CANCELLED'];

/** The items of a report grouped by outcome, in a fixed order; empty groups are left out. */
export function reportGroups(items: readonly ImportItem[]): { outcome: ImportOutcome; items: ImportItem[] }[] {
  return OUTCOMES.map((outcome) => ({ outcome, items: items.filter((item) => item.result?.outcome === outcome) })).filter(
    (group) => group.items.length > 0,
  );
}

/** The report of a finished import: every item with its result and translated reason, kept in the history until removed. */
@Component({
  selector: 'app-import-report',
  imports: [TranslatePipe, UiNumber, ChapterStatusFilter, LocalChapterBadge],
  templateUrl: './import-report.html',
  styleUrl: './import-report.scss',
})
export class ImportReport {
  protected readonly imports = inject(ChapterImportSession);
  protected readonly statuses = inject(ChapterStatusResults).list(
    computed(() => this.imports.session()?.items ?? []),
    importStatusLookup,
  );
  protected readonly groups = computed(() => reportGroups(this.statuses.matches()));
  protected readonly outcome = outcomeKey;
  protected readonly reason = reasonKey;

  protected title(libraryId: string | null | undefined) {
    return libraryId ? (this.imports.session()?.works[libraryId] ?? '') : '';
  }
}
import { ChapterStatusResults } from '../../../core/library/chapter-status-results.js';
import { ChapterStatusFilter } from '../../../shared/ui/chapter-status-filter/chapter-status-filter.js';
import { LocalChapterBadge } from '../../../shared/ui/local-chapter-badge/local-chapter-badge.js';
import { importStatusLookup } from '../data-access/import-status-lookup.js';
