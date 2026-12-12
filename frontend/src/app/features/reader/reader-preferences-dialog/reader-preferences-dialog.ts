import { LucideX } from '@lucide/angular';
import { Component, ElementRef, effect, input, output, viewChild } from '@angular/core';
import { TranslatePipe } from '@ngx-translate/core';
import type { ReaderOptions } from '../../../core/api/reader.models.js';
import { ReaderOptionsForm } from '../../../shared/ui/reader-options-form/reader-options-form.js';

/**
 * Reader options of the open work. Every change applies at once and is saved as this work's
 * customization; "Use default" deletes it. A failed save shows the error and the options return
 * to the last confirmed values (owned by the reader session).
 */
@Component({
  selector: 'app-reader-preferences-dialog',
  imports: [LucideX, TranslatePipe, ReaderOptionsForm],
  templateUrl: './reader-preferences-dialog.html',
  styleUrl: './reader-preferences-dialog.scss',
})
export class ReaderPreferencesDialog {
  readonly open = input(false);
  readonly options = input.required<ReaderOptions>();
  readonly customized = input(false);
  readonly saving = input(false);
  /** Translation key of the last failed save. */
  readonly error = input('');
  readonly changed = output<Partial<ReaderOptions>>();
  readonly useDefault = output<void>();
  readonly closed = output<void>();
  private readonly dialog = viewChild<ElementRef<HTMLDialogElement>>('dialog');

  constructor() {
    effect(() => {
      const element = this.dialog()?.nativeElement;

      if (!element) {
        return;
      }

      if (this.open() && !element.open) {
        element.showModal?.();
      } else if (!this.open() && element.open) {
        element.close();
      }
    });
  }

  protected change(patch: Partial<ReaderOptions>) {
    this.changed.emit(patch);
  }

  protected reset() {
    this.useDefault.emit();
  }

  /** Escape and the close button close only the pop-up, never the reader behind it. */
  protected close(event?: Event) {
    event?.preventDefault();
    event?.stopPropagation();
    this.closed.emit();
  }
}
