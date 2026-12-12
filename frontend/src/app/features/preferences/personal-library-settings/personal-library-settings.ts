import { Component, DestroyRef, computed, inject, signal } from '@angular/core';
import { TranslatePipe } from '@ngx-translate/core';
import { errorMessage } from '../../../core/api/api-errors.js';
import { PersonalLibraryApi } from '../../../core/api/personal-library-api.js';
import { PersonalCategories } from '../../../core/library/personal-categories.js';
import { CategoryMultiSelect } from '../../../shared/ui/category-multi-select/category-multi-select.js';
import { registerPagePart } from '../../../shared/ui/page-form.js';
import { SettingsSection } from '../../../shared/ui/settings-section/settings-section.js';

interface LibraryPreferences {
  autoAdd: boolean;
  defaultCategoryIds: string[];
}

/**
 * "Minha biblioteca": automatic inclusion of new server works and the default personal categories
 * every new link takes. Both are a draft until the page's "Salvar" writes them together.
 */
@Component({
  imports: [TranslatePipe, CategoryMultiSelect, SettingsSection],
  selector: 'app-personal-library-settings',
  styleUrl: './personal-library-settings.scss',
  templateUrl: './personal-library-settings.html',
})
export class PersonalLibrarySettings {
  private readonly api = inject(PersonalLibraryApi);
  protected readonly categories = inject(PersonalCategories);
  private readonly destroyRef = inject(DestroyRef);
  private readonly autoAddState = signal<boolean | null>(null);
  private readonly defaultsState = signal<readonly string[] | null>(null);
  private readonly errorState = signal('');
  protected readonly autoAdd = this.autoAddState.asReadonly();
  protected readonly defaults = this.defaultsState.asReadonly();
  protected readonly error = this.errorState.asReadonly();
  protected readonly loaded = computed(() => this.autoAdd() !== null && this.defaults() !== null);

  constructor() {
    registerPagePart<LibraryPreferences>(
      this.loaded,
      () => ({ autoAdd: this.autoAdd() === true, defaultCategoryIds: [...(this.defaults() ?? [])] }),
      (saved) => {
        this.autoAddState.set(saved.autoAdd);
        this.defaultsState.set(saved.defaultCategoryIds);
      },
    );
    void this.load();
  }

  protected async load() {
    this.errorState.set('');

    try {
      const [preferences, defaults] = await Promise.all([this.api.preferences(), this.api.defaultCategories(), this.categories.reload()]);

      if (!this.destroyRef.destroyed) {
        this.autoAddState.set(preferences.autoAdd);
        this.defaultsState.set(defaults.categoryIds);
      }
    } catch (error) {
      if (!this.destroyRef.destroyed) {
        this.errorState.set(errorMessage(error));
      }
    }
  }

  protected setAutoAdd(value: boolean) {
    this.autoAddState.set(value);
  }

  protected selectDefaults(categoryIds: readonly string[]) {
    this.defaultsState.set(categoryIds);
  }
}
