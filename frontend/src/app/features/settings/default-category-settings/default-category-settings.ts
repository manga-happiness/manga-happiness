import { SettingsSection } from '../../../shared/ui/settings-section/settings-section.js';
import { Component, inject, input, model } from '@angular/core';
import { TranslatePipe } from '@ngx-translate/core';
import { LibraryCategories } from '../../../core/library/library-categories.js';
import { CategoryMultiSelect } from '../../../shared/ui/category-multi-select/category-multi-select.js';

/** The default server categories, given to every work when it enters the library; saved by the automation tab. */
@Component({
  selector: 'app-default-category-settings',
  imports: [SettingsSection, TranslatePipe, CategoryMultiSelect],
  templateUrl: './default-category-settings.html',
  styleUrl: './default-category-settings.scss',
})
export class DefaultCategorySettings {
  protected readonly categories = inject(LibraryCategories);
  readonly selected = model.required<readonly string[]>();
  readonly disabled = input(false);

  constructor() {
    void this.categories.reload().catch(() => undefined);
  }
}
