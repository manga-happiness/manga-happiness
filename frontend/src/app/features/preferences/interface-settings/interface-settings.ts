import { Component, inject, signal } from '@angular/core';
import { FormsModule } from '@angular/forms';
import { TranslatePipe } from '@ngx-translate/core';
import { Language } from '../../../core/localization/language.js';
import { registerPagePart } from '../../../shared/ui/page-form.js';
import { SettingsSection } from '../../../shared/ui/settings-section/settings-section.js';

interface InterfacePreferences {
  language: string;
}

@Component({
  selector: 'app-interface-settings',
  imports: [FormsModule, TranslatePipe, SettingsSection],
  templateUrl: './interface-settings.html',
  styleUrl: './interface-settings.scss',
})
export class InterfaceSettings {
  protected readonly language = inject(Language);
  protected readonly selected = signal(this.language.preference() as string);

  constructor() {
    registerPagePart<InterfacePreferences>(
      () => !this.language.loading(),
      () => ({ language: this.selected() }),
      (saved) => {
        this.language.confirm(saved.language);
        this.selected.set(this.language.preference());
      },
    );
  }
}
