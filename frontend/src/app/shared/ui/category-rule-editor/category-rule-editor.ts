import { Component, input, model } from '@angular/core';
import { TranslatePipe } from '@ngx-translate/core';
import type { Category, CategoryRule } from '../../../core/api/categories.models.js';
import { CategoryMultiSelect } from '../category-multi-select/category-multi-select.js';

/**
 * Edits one category rule with two multiple-choice selectors: the categories a use applies to
 * ("Sem categoria" included) and the ones it never applies to. An empty inclusion list means every work.
 */
@Component({
  selector: 'app-category-rule-editor',
  imports: [TranslatePipe, CategoryMultiSelect],
  templateUrl: './category-rule-editor.html',
  styleUrl: './category-rule-editor.scss',
})
export class CategoryRuleEditor {
  readonly categories = input.required<readonly Category[]>();
  readonly disabled = input(false);
  readonly rule = model<CategoryRule>({ include: [], exclude: [] });

  protected include(values: readonly string[]) {
    this.rule.set({ ...this.rule(), include: [...values] });
  }

  protected exclude(values: readonly string[]) {
    this.rule.set({ ...this.rule(), exclude: [...values] });
  }
}
