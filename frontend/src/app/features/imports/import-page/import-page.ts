import { LucideArrowLeft, LucideLoaderCircle } from '@lucide/angular';
import { Component, DestroyRef, computed, effect, inject } from '@angular/core';
import { toSignal } from '@angular/core/rxjs-interop';
import { ActivatedRoute, Router, RouterLink } from '@angular/router';
import { TranslatePipe } from '@ngx-translate/core';
import { ButtonModule } from '@openng/optimus-ui/button';
import { map } from 'rxjs';
import { draft } from '../../../core/api/chapter-import.models.js';
import { Confirmation } from '../../../shared/ui/confirmation.js';
import { ChapterImportSession, IMPORT_STEPS } from '../data-access/chapter-import-session.js';
import { ImportProgress } from '../import-progress/import-progress.js';
import { ImportReport } from '../import-report/import-report.js';
import { ImportReview } from '../import-review/import-review.js';
import { ImportUpload } from '../import-upload/import-upload.js';

/** The address of a new import, before its draft exists. */
export const NEW_IMPORT = 'new';

/**
 * One chapter import of curators and administrators. `/import/chapters/new` opens the upload of a
 * new draft, created on the server with the first file; the address then moves to the draft's own
 * `/import/chapters/<id>`, which reopens it in the step where it stopped. An import of the queue or
 * the history opens on its progress or its report. The list of every import is
 * `/import/chapters`; this screen never sends there by itself, except after putting the draft in
 * the queue or discarding it.
 */
@Component({
  selector: 'app-import-page',
  imports: [
    LucideArrowLeft,
    LucideLoaderCircle,
    RouterLink,
    TranslatePipe,
    ButtonModule,
    ImportUpload,
    ImportReview,
    ImportProgress,
    ImportReport,
  ],
  providers: [ChapterImportSession],
  templateUrl: './import-page.html',
  styleUrl: './import-page.scss',
})
export class ImportPage {
  protected readonly imports = inject(ChapterImportSession);
  private readonly confirmation = inject(Confirmation);
  private readonly destroyRef = inject(DestroyRef);
  private readonly router = inject(Router);
  private readonly routeId = toSignal(inject(ActivatedRoute).paramMap.pipe(map((params) => params.get('id'))));
  protected readonly steps = IMPORT_STEPS;
  /** Whether the import is still a draft of the caller, which the screen moves through its steps. */
  protected readonly editable = computed(() => {
    const session = this.imports.session();

    return !session || draft(session.state);
  });

  constructor() {
    const id = this.routeId();

    void this.imports.load(id && id !== NEW_IMPORT ? id : null);
    // Once the first file created the draft, the address names it, so a reload reopens it.
    effect(() => {
      const session = this.imports.session();

      if (session && this.routeId() === NEW_IMPORT) {
        void this.router.navigate(['/import/chapters', session.id], { replaceUrl: true });
      }
    });
  }

  protected position(step: string): number {
    return (this.steps as readonly string[]).indexOf(step);
  }

  protected async retry() {
    const id = this.imports.session()?.id;

    if (id && (await this.imports.retryFailed())) {
      void this.router.navigate(['/import/chapters'], { queryParams: { tab: 'queue', highlight: id } });
    }
  }

  protected newImport() {
    void this.router.navigate(['/import/chapters', NEW_IMPORT]);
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

      if (!this.imports.error()) {
        void this.router.navigate(['/import/chapters'], { queryParams: { tab: 'drafts' } });
      }
    }
  }
}
