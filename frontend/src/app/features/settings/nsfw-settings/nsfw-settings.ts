import { SettingsSection } from '../../../shared/ui/settings-section/settings-section.js';
import { registerPagePart } from '../../../shared/ui/page-form.js';
import { Component, DestroyRef, inject, signal, type WritableSignal } from '@angular/core';
import { FormsModule } from '@angular/forms';
import { TranslatePipe } from '@ngx-translate/core';
import { ToggleSwitchModule } from '@openng/optimus-ui/toggleswitch';
import { errorMessage } from '../../../core/api/api-errors.js';
import { NsfwApi } from '../../../core/api/nsfw-api.js';
import { Confirmation } from '../../../shared/ui/confirmation.js';

/**
 * Server settings section for the NSFW classification of works: whether an admission copies the
 * source's value (later admissions only) and the confirmed classification of every current work as No.
 */
@Component({
  selector: 'app-nsfw-settings',
  imports: [SettingsSection, FormsModule, TranslatePipe, ToggleSwitchModule],
  templateUrl: './nsfw-settings.html',
  styleUrl: './nsfw-settings.scss',
})
export class NsfwSettings {
  private readonly api = inject(NsfwApi);
  private readonly confirmation = inject(Confirmation);
  private readonly destroyRef = inject(DestroyRef);
  protected readonly propagate = signal<boolean | null>(null);
  protected readonly busy = signal(false);
  protected readonly error = signal('');
  protected readonly bulkError = signal('');
  protected readonly disabled = signal<number | null>(null);
  private operation = 0;

  constructor() {
    this.destroyRef.onDestroy(() => this.operation++);
    registerPagePart(
      () => this.propagate() !== null,
      () => ({ nsfw: { propagateSourceNsfw: this.propagate() } }),
      ({ nsfw }: { nsfw: { propagateSourceNsfw: boolean } }) => this.propagate.set(nsfw.propagateSourceNsfw),
    );
    void this.load();
  }

  protected async load() {
    const token = ++this.operation;

    this.error.set('');

    try {
      const settings = await this.api.settings();

      if (token === this.operation) this.propagate.set(settings.propagateSourceNsfw);
    } catch (error) {
      if (token === this.operation) this.error.set(errorMessage(error));
    }
  }

  protected async disableAll() {
    if (this.busy()) return;

    const accepted = await this.confirmation.ask(
      {
        header: 'nsfw.settings.disableAll.confirmTitle',
        message: 'nsfw.settings.disableAll.consequence',
        accept: 'nsfw.settings.disableAll.confirm',
        reject: 'nsfw.settings.disableAll.keep',
        destructive: true,
      },
      this.destroyRef,
    );

    if (!accepted) return;

    await this.run(this.bulkError, async () => {
      const result = await this.api.disableAll();

      return () => this.disabled.set(result.changed);
    });
  }

  private async run(errorState: WritableSignal<string>, work: () => Promise<() => void>) {
    if (this.busy()) return;

    const token = ++this.operation;

    this.busy.set(true);
    errorState.set('');
    this.disabled.set(null);

    try {
      const apply = await work();

      if (token === this.operation) apply();
    } catch (error) {
      if (token === this.operation) errorState.set(errorMessage(error));
    } finally {
      if (token === this.operation) this.busy.set(false);
    }
  }
}
