import { LucideChevronDown } from '@lucide/angular';
import { Component, computed, inject, input, model, output } from '@angular/core';
import { FormsModule } from '@angular/forms';
import { TranslatePipe, TranslateService } from '@ngx-translate/core';
import type { OverlayOptions } from '@openng/optimus-ui/api';
import { MultiSelectModule } from '@openng/optimus-ui/multiselect';
import type { Category } from '../../../core/api/categories.models.js';
import { UNCATEGORIZED } from '../../../core/api/categories.models.js';
import { Language } from '../../../core/localization/language.js';

@Component({
  imports: [FormsModule, LucideChevronDown, MultiSelectModule, TranslatePipe],
  selector: 'app-category-multi-select',
  styleUrl: './category-multi-select.scss',
  templateUrl: './category-multi-select.html',
})
export class CategoryMultiSelect {
  readonly categories = input.required<readonly Category[]>();
  readonly label = input.required<string>();
  readonly uncategorized = input(false);
  readonly disabled = input(false);
  readonly compact = input(false);
  readonly selected = model<readonly string[]>([]);
  readonly closed = output<void>();
  private readonly language = inject(Language);
  private readonly translate = inject(TranslateService);
  protected readonly compactOverlay: OverlayOptions = {
    responsive: { breakpoint: '760px', direction: 'bottom' },
  };
  protected readonly selectedNames = computed(() => {
    const byId = new Map(this.categories().map(({ id, name }) => [id, name]));

    return this.selected().flatMap((id) => byId.get(id) ?? []);
  });
  protected readonly options = computed(() => {
    const categories = this.categories();

    if (!this.uncategorized()) {
      return [...categories];
    }

    this.language.effective();

    return [{ id: UNCATEGORIZED, name: String(this.translate.instant('categories.uncategorized')) }, ...categories];
  });

  protected select(value: readonly string[] | null) {
    this.selected.set(value ?? []);
  }
}
