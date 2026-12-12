import { SettingsSection } from '../../../shared/ui/settings-section/settings-section.js';
import { Component, computed, inject, input, model } from '@angular/core';
import { FormsModule } from '@angular/forms';
import { TranslatePipe } from '@ngx-translate/core';
import { READAHEAD_COUNTS, type Readahead } from '../../../core/api/automation.models.js';
import { LibraryCategories } from '../../../core/library/library-categories.js';
import { CategoryRuleEditor } from '../../../shared/ui/category-rule-editor/category-rule-editor.js';

@Component({
  selector: 'app-readahead-settings',
  imports: [SettingsSection, FormsModule, TranslatePipe, CategoryRuleEditor],
  templateUrl: './readahead-settings.html',
  styleUrl: './readahead-settings.scss',
})
export class ReadaheadSettings {
  protected readonly categories = inject(LibraryCategories);
  protected readonly counts = READAHEAD_COUNTS;
  readonly value = model.required<Readahead>();
  readonly disabled = input(false);
  protected readonly optionsDisabled = computed(() => this.disabled() || this.value().count === 0);

  protected change(patch: Partial<Readahead>) {
    this.value.set({ ...this.value(), ...patch });
  }
}
