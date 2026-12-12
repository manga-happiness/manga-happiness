import { Component, input, output, signal } from '@angular/core';
import { TranslatePipe } from '@ngx-translate/core';
import type { ReaderOptions } from '../../../core/api/reader.models.js';

let next = 0;

/**
 * The reader options shared by the user's default and a work's customization. Each change is
 * reported as a patch at once; direction and double page do not apply to vertical mode. An invalid
 * start image is reported as a field error and never emitted.
 */
@Component({
  selector: 'app-reader-options-form',
  imports: [TranslatePipe],
  templateUrl: './reader-options-form.html',
  styleUrl: './reader-options-form.scss',
})
export class ReaderOptionsForm {
  readonly options = input.required<ReaderOptions>();
  readonly disabled = input(false);
  readonly changed = output<Partial<ReaderOptions>>();
  protected readonly id = `reader-options-${++next}`;
  protected readonly startError = signal(false);

  protected set(patch: Partial<ReaderOptions>) {
    this.changed.emit(patch);
  }

  /** Accepts whole image positions from 1; anything else keeps the saved value. */
  protected setStart(value: string) {
    const start = Number(value);

    if (!Number.isInteger(start) || start < 1 || start > 100_000) {
      this.startError.set(true);

      return;
    }

    this.startError.set(false);

    if (start !== this.options().doublePageStart) {
      this.changed.emit({ doublePageStart: start });
    }
  }
}
