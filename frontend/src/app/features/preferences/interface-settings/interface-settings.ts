import { Component, inject, signal } from '@angular/core';
import { FormsModule } from '@angular/forms';
import { TranslatePipe } from '@ngx-translate/core';
import { ToggleSwitchModule } from '@openng/optimus-ui/toggleswitch';
import { NsfwPreference } from '../../../core/library/nsfw-preference.js';
import { Language } from '../../../core/localization/language.js';
import { registerPagePart } from '../../../shared/ui/page-form.js';
import { SettingsSection } from '../../../shared/ui/settings-section/settings-section.js';

interface InterfacePreferences {
  language: string;
  hideNsfw: boolean;
}

/**
 * "Interface": the interface language and whether lists start hiding NSFW works. Both are a draft;
 * the interface changes language and lists read the new default only after the page's "Salvar".
 */
@Component({
  selector: 'app-interface-settings',
  imports: [FormsModule, TranslatePipe, ToggleSwitchModule, SettingsSection],
  templateUrl: './interface-settings.html',
  styleUrl: './interface-settings.scss',
})
export class InterfaceSettings {
  protected readonly language = inject(Language);
  private readonly nsfw = inject(NsfwPreference);
  protected readonly selected = signal(this.language.preference() as string);
  /** "Ocultar obras NSFW por padrão", as a draft; null until the preference loads. */
  protected readonly hideNsfw = signal<boolean | null>(null);

  constructor() {
    registerPagePart<InterfacePreferences>(
      () => this.hideNsfw() !== null && !this.language.loading(),
      () => ({ language: this.selected(), hideNsfw: this.hideNsfw() }),
      (saved) => {
        this.language.confirm(saved.language);
        this.nsfw.confirm({ hideNsfw: saved.hideNsfw });
        this.selected.set(this.language.preference());
        this.hideNsfw.set(saved.hideNsfw);
      },
    );
    void this.nsfw.load().then(() => this.hideNsfw.set(this.nsfw.hide()));
  }
}
