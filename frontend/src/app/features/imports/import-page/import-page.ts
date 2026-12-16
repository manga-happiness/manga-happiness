import { LucideLoaderCircle } from '@lucide/angular';
import { Component, DestroyRef, effect, inject } from '@angular/core';
import { toSignal } from '@angular/core/rxjs-interop';
import { ActivatedRoute, Router } from '@angular/router';
import { TranslatePipe } from '@ngx-translate/core';
import { ButtonModule } from '@openng/optimus-ui/button';
import { map } from 'rxjs';
import { Confirmation } from '../../../shared/ui/confirmation.js';
import { ChapterImportSession, IMPORT_STEPS } from '../data-access/chapter-import-session.js';
import { ImportProgress } from '../import-progress/import-progress.js';
import { ImportReport } from '../import-report/import-report.js';
import { ImportReview } from '../import-review/import-review.js';
import { ImportUpload } from '../import-upload/import-upload.js';

/**
 * The chapter import of curators and administrators, in steps with their own addresses:
 * `/import/chapters/upload`, `analysis`, `review`, `confirmation` and `report`. The durable session
 * decides the step, so the address always follows it; without a session the import opens on the
 * upload step, and analyzing the files is what moves it forward. "Nova importação" on the report
 * discards the report and opens the upload step.
 */
@Component({
  selector: 'app-import-page',
  imports: [LucideLoaderCircle, TranslatePipe, ButtonModule, ImportUpload, ImportReview, ImportProgress, ImportReport],
  providers: [ChapterImportSession],
  templateUrl: './import-page.html',
  styleUrl: './import-page.scss',
})
export class ImportPage {
  protected readonly imports = inject(ChapterImportSession);
  private readonly confirmation = inject(Confirmation);
  private readonly destroyRef = inject(DestroyRef);
  private readonly router = inject(Router);
  private readonly routeStep = toSignal(inject(ActivatedRoute).paramMap.pipe(map((params) => params.get('step'))));
  protected readonly steps = IMPORT_STEPS;

  constructor() {
    void this.imports.load();
    // The address shows the step the session is in; another or a missing step is replaced by it.
    effect(() => {
      const step = this.imports.step();

      if (this.imports.loaded() && this.routeStep() !== step) {
        void this.router.navigate(['/import/chapters', step], { replaceUrl: true });
      }
    });
  }

  protected position(step: string): number {
    return (this.steps as readonly string[]).indexOf(step);
  }

  protected async discard() {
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
      await this.imports.discard();
    }
  }
}
