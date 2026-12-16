import { LucideLoaderCircle } from '@lucide/angular';
import { Component, computed, inject } from '@angular/core';
import { TranslatePipe } from '@ngx-translate/core';
import { ProgressBarModule } from '@openng/optimus-ui/progressbar';
import { UiNumber } from '../../../shared/presentation/ui-number.js';
import { ChapterImportSession } from '../data-access/chapter-import-session.js';
import { importProgress, percentOf } from '../data-access/import-progress.js';

/**
 * The confirmation step while the server applies the import: one bar for the works and one for
 * the chapters already imported, each with its count as text, and the work being imported now.
 * The session is polled by [ChapterImportSession], so the bars follow the results the server records.
 */
@Component({
  imports: [LucideLoaderCircle, TranslatePipe, ProgressBarModule, UiNumber],
  selector: 'app-import-progress',
  styleUrl: './import-progress.scss',
  templateUrl: './import-progress.html',
})
export class ImportProgress {
  private readonly imports = inject(ChapterImportSession);

  protected readonly progress = computed(() => importProgress(this.imports.session() ?? { items: [] }));
  protected readonly worksPercent = computed(() => percentOf(this.progress().works));
  protected readonly chaptersPercent = computed(() => percentOf(this.progress().chapters));
  /** Title of the work being imported now, when the session knows it. */
  protected readonly currentWork = computed(() => {
    const id = this.progress().currentLibraryId;

    return id ? (this.imports.session()?.works[id] ?? null) : null;
  });
}
