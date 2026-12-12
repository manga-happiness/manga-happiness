import { Component, computed, input } from '@angular/core';
import { TranslatePipe } from '@ngx-translate/core';
import { ProgressBarModule } from '@openng/optimus-ui/progressbar';
import type { MaintenanceRun } from '../../../core/api/automation.models.js';
import { maintenanceActive } from '../../../core/api/automation.models.js';
import { UiNumber } from '../../../shared/presentation/ui-number.js';

/**
 * The progress of one chapter maintenance run, shared by the maintenance sections: the "current"
 * or "last" heading, the summary line the section projects (its own parameters and the state as
 * text), the chapters bar, the chapter in progress with its files bar (only while the run is
 * active) and the converted, already, failed and remaining counts. Every bar carries its numbers
 * as text, so nothing depends on colour alone.
 */
@Component({
  imports: [TranslatePipe, ProgressBarModule, UiNumber],
  selector: 'app-maintenance-run-progress',
  styleUrl: './maintenance-run-progress.scss',
  templateUrl: './maintenance-run-progress.html',
})
export class MaintenanceRunProgress {
  readonly run = input.required<MaintenanceRun>();

  protected readonly active = computed(() => maintenanceActive(this.run()));
  /** Chapters already handled by the run, out of its total, as a percentage. */
  protected readonly percent = computed(() => {
    const run = this.run();

    return run.total > 0 ? Math.round(((run.total - run.remaining) / run.total) * 100) : 0;
  });
  /** The chapter being processed, shown only while the run is active. */
  protected readonly chapter = computed(() => {
    const run = this.run();

    return maintenanceActive(run) ? (run.current ?? null) : null;
  });
  /** Files of the current chapter already handled, out of its files, as a percentage. */
  protected readonly chapterPercent = computed(() => {
    const chapter = this.chapter();

    return chapter && chapter.filesTotal > 0 ? Math.min(100, Math.round((chapter.filesDone / chapter.filesTotal) * 100)) : 0;
  });
}
