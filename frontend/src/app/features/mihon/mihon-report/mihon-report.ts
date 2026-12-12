import { ChapterStatusResults } from '../../../core/library/chapter-status-results.js';
import { ChapterStatusFilter } from '../../../shared/ui/chapter-status-filter/chapter-status-filter.js';
import { Component, computed, inject, input } from '@angular/core';
import { RouterLink } from '@angular/router';
import { TranslatePipe } from '@ngx-translate/core';
import type { MihonKind } from '../../../core/api/mihon.models.js';
import { UiNumber } from '../../../shared/presentation/ui-number.js';
import { MihonImportSession } from '../data-access/mihon-import-session.js';

/**
 * The report of an applied import: works applied, skipped and failed, chapters merged or without an
 * equivalent, the data of the backup that has no equivalent here by kind, and (personal import) the
 * tracker links still waiting for a connection.
 */
@Component({
  selector: 'app-mihon-report',
  imports: [RouterLink, TranslatePipe, UiNumber, ChapterStatusFilter],
  templateUrl: './mihon-report.html',
  styleUrl: './mihon-report.scss',
})
export class MihonReport {
  protected readonly imports = inject(MihonImportSession);
  readonly kind = input.required<MihonKind>();
  protected readonly works = computed(() => this.imports.session()?.works ?? []);
  protected readonly statuses = inject(ChapterStatusResults).list(this.works, (work) => work.target);
  protected readonly totals = computed(() => {
    const works = this.works();

    return {
      applied: works.filter((work) => work.state === 'APPLIED').length,
      skipped: works.filter((work) => work.state === 'SKIPPED').length,
      failed: works.filter((work) => work.state === 'FAILED').length,
      admitted: works.filter((work) => work.result?.admitted).length,
      chapters: works.reduce((sum, work) => sum + (work.result?.chaptersApplied ?? 0), 0),
      unmatched: works.reduce((sum, work) => sum + (work.result?.chaptersUnmatched ?? 0), 0),
      categories: works.reduce((sum, work) => sum + (work.result?.categoriesAdded ?? 0), 0),
      linksCreated: works.flatMap((work) => work.links).filter((link) => link.state === 'CREATED').length,
      linksKept: works.flatMap((work) => work.links).filter((link) => link.state === 'KEPT_EXISTING').length,
    };
  });
  protected readonly pendingLinks = computed(() =>
    this.statuses
      .matches()
      .filter((work) => work.state === 'APPLIED')
      .flatMap((work) => work.links.filter((link) => link.state === 'PENDING').map((link) => ({ work, link }))),
  );
  protected readonly ignored = computed(() => Object.entries(this.imports.session()?.ignored ?? {}).filter(([, count]) => count > 0));
  protected readonly problems = computed(() =>
    this.statuses.matches().filter((work) => work.state === 'FAILED' || (work.result?.chaptersUnmatched ?? 0) > 0),
  );
}
