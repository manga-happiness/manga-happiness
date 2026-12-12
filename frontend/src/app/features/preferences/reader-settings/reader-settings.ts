import { Component, DestroyRef, inject } from '@angular/core';
import { TranslatePipe } from '@ngx-translate/core';
import type { ReaderOptions } from '../../../core/api/reader.models.js';
import { Confirmation } from '../../../shared/ui/confirmation.js';
import { registerPagePart } from '../../../shared/ui/page-form.js';
import { ReaderOptionsForm } from '../../../shared/ui/reader-options-form/reader-options-form.js';
import { SettingsSection } from '../../../shared/ui/settings-section/settings-section.js';
import { ReaderDefaults } from '../data-access/reader-defaults.js';

/**
 * "Leitor": the default reader options for every work without a customization, a draft saved by the
 * page's "Salvar", and "Apply to all works", a direct action after a confirmation that never applies
 * nor discards the draft.
 */
@Component({
  selector: 'app-reader-settings',
  imports: [TranslatePipe, ReaderOptionsForm, SettingsSection],
  providers: [ReaderDefaults],
  templateUrl: './reader-settings.html',
  styleUrl: './reader-settings.scss',
})
export class ReaderSettings {
  protected readonly reader = inject(ReaderDefaults);
  private readonly confirmation = inject(Confirmation);
  private readonly destroyRef = inject(DestroyRef);

  constructor() {
    registerPagePart<{ reader: ReaderOptions }>(
      () => this.reader.loaded() && !this.reader.loading(),
      () => ({ reader: this.reader.draft() }),
      (saved) => this.reader.confirm(saved.reader),
    );
    void this.reader.load();
  }

  protected edit(patch: Partial<ReaderOptions>) {
    this.reader.edit(patch);
  }

  protected async applyToAll() {
    const accepted = await this.confirmation.ask(
      {
        header: 'preferences.reader.applyAll.title',
        message: 'preferences.reader.applyAll.message',
        accept: 'preferences.reader.applyAll.confirm',
        reject: 'preferences.reader.applyAll.cancel',
        destructive: true,
      },
      this.destroyRef,
    );

    if (accepted) {
      await this.reader.discardCustomizations();
    }
  }
}
