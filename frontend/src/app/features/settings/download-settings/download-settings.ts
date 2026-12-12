import { SettingsSection } from '../../../shared/ui/settings-section/settings-section.js';
import { Component, inject, input, model } from '@angular/core';
import { FormsModule } from '@angular/forms';
import { TranslatePipe } from '@ngx-translate/core';
import { ToggleSwitchModule } from '@openng/optimus-ui/toggleswitch';
import type { AutomaticDownloads } from '../../../core/api/automation.models.js';
import { LibraryCategories } from '../../../core/library/library-categories.js';
import { CategoryRuleEditor } from '../../../shared/ui/category-rule-editor/category-rule-editor.js';

/** Automatic downloads of discovered chapters: on or off, duplicates and categories, saved by the automation tab. */
@Component({
  selector: 'app-download-settings',
  imports: [SettingsSection, FormsModule, TranslatePipe, ToggleSwitchModule, CategoryRuleEditor],
  templateUrl: './download-settings.html',
  styleUrl: './download-settings.scss',
})
export class DownloadSettings {
  protected readonly categories = inject(LibraryCategories);
  readonly value = model.required<AutomaticDownloads>();
  readonly disabled = input(false);

  protected change(patch: Partial<AutomaticDownloads>) {
    this.value.set({ ...this.value(), ...patch });
  }
}
