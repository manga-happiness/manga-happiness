import { registerPagePart } from '../../../shared/ui/page-form.js';
import { Component, computed, inject, signal } from '@angular/core';
import { TranslatePipe } from '@ngx-translate/core';
import { AutomationApi } from '../../../core/api/automation-api.js';
import { errorMessage } from '../../../core/api/api-errors.js';
import { DefaultCategorySettings } from '../default-category-settings/default-category-settings.js';

@Component({
  selector: 'app-default-categories-form',
  imports: [TranslatePipe, DefaultCategorySettings],
  templateUrl: './default-categories-form.html',
  styleUrl: './default-categories-form.scss',
})
export class DefaultCategoriesForm {
  private readonly api = inject(AutomationApi);
  protected readonly selected = signal<readonly string[]>([]);
  private readonly confirmed = signal<readonly string[] | null>(null);
  protected readonly loaded = computed(() => this.confirmed() !== null);
  protected readonly loadError = signal('');

  constructor() {
    registerPagePart(
      this.loaded,
      () => ({ categories: { categoryIds: this.selected() } }),
      ({ categories }: { categories: { categoryIds: string[] } }) => this.confirm(categories.categoryIds),
    );
    void this.load();
  }

  protected async load() {
    this.loadError.set('');

    try {
      this.confirm((await this.api.defaultCategories()).categoryIds);
    } catch (error) {
      this.loadError.set(errorMessage(error));
    }
  }

  private confirm(ids: readonly string[]) {
    this.confirmed.set(ids);
    this.selected.set(ids);
  }
}
