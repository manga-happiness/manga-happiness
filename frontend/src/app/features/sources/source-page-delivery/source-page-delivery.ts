import { Component, computed, effect, inject, input, signal, untracked } from '@angular/core';
import { TranslatePipe } from '@ngx-translate/core';
import { errorMessage } from '../../../core/api/api-errors.js';
import { RuntimeApi } from '../../../core/api/runtime-api.js';
import type { Session, SourcePageDelivery as SavedPageDelivery } from '../../../core/api/runtime.models.js';
import { UiDate } from '../../../shared/presentation/ui-date.js';

/**
 * Whether a challenge solver may deliver the pages of a source when its site refuses the server, and the one that does
 * it now. The switch saves by itself; responses for a previous source are ignored.
 */
@Component({
  selector: 'app-source-page-delivery',
  imports: [TranslatePipe, UiDate],
  templateUrl: './source-page-delivery.html',
  styleUrl: './source-page-delivery.scss',
})
export class SourcePageDelivery {
  private readonly api = inject(RuntimeApi);
  readonly sourceId = input.required<string>();
  readonly admin = input.required<boolean>();
  readonly session = input<Session>();
  protected readonly saved = signal<SavedPageDelivery | null>(null);
  protected readonly busy = signal(false);
  protected readonly error = signal('');
  protected readonly delivering = computed(() => {
    const delivery = this.session()?.pageDelivery;

    return delivery && delivery.until > Date.now() ? delivery : null;
  });
  private selection = 0;

  constructor() {
    effect(() => {
      const id = this.sourceId();

      untracked(() => void this.load(id));
    });
  }

  private async load(sourceId: string) {
    const selection = ++this.selection;

    this.saved.set(null);
    this.busy.set(false);
    this.error.set('');

    try {
      const result = await this.api.pageDelivery(sourceId);

      if (selection === this.selection) this.saved.set(result);
    } catch (error) {
      if (selection === this.selection) this.error.set(errorMessage(error));
    }
  }

  protected async allow(toggle: HTMLInputElement) {
    if (!this.admin() || this.busy()) return;
    const selection = this.selection;

    this.busy.set(true);
    this.error.set('');

    try {
      const result = await this.api.savePageDelivery(this.sourceId(), toggle.checked);

      if (selection === this.selection) this.saved.set(result);
    } catch (error) {
      if (selection === this.selection) {
        // The switch goes back to what the server still has.
        toggle.checked = this.saved()?.allowed ?? false;
        this.error.set(errorMessage(error));
      }
    } finally {
      if (selection === this.selection) this.busy.set(false);
    }
  }
}
