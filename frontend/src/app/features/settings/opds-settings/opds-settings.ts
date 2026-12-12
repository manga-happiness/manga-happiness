import { SettingsSection } from '../../../shared/ui/settings-section/settings-section.js';
import { registerPagePart } from '../../../shared/ui/page-form.js';
import { Component, DestroyRef, inject, signal } from '@angular/core';
import { FormsModule } from '@angular/forms';
import { TranslatePipe } from '@ngx-translate/core';
import { ToggleSwitchModule } from '@openng/optimus-ui/toggleswitch';
import { errorMessage } from '../../../core/api/api-errors.js';
import { OpdsSettingsApi } from '../../../core/api/opds-settings-api.js';

/**
 * Server settings section for the OPDS catalog: "Permitir OPDS", on by default. Turned off, every
 * OPDS request answers "not found" without asking for credentials, and keys keep their options.
 */
@Component({
  selector: 'app-opds-settings',
  imports: [SettingsSection, FormsModule, TranslatePipe, ToggleSwitchModule],
  templateUrl: './opds-settings.html',
  styleUrl: './opds-settings.scss',
})
export class OpdsSettings {
  private readonly api = inject(OpdsSettingsApi);
  private readonly destroyRef = inject(DestroyRef);
  protected readonly allowed = signal<boolean | null>(null);
  protected readonly error = signal('');
  private operation = 0;

  constructor() {
    this.destroyRef.onDestroy(() => this.operation++);
    registerPagePart(
      () => this.allowed() !== null,
      () => ({ opds: { allowed: this.allowed() } }),
      ({ opds }: { opds: { allowed: boolean } }) => this.allowed.set(opds.allowed),
    );
    void this.load();
  }

  protected async load() {
    const token = ++this.operation;

    this.error.set('');

    try {
      const settings = await this.api.settings();

      if (token === this.operation) this.allowed.set(settings.allowed);
    } catch (error) {
      if (token === this.operation) this.error.set(errorMessage(error));
    }
  }
}
