import { SettingsSection } from '../../../shared/ui/settings-section/settings-section.js';
import { LucideLoaderCircle } from '@lucide/angular';
import { Component, inject, input, model } from '@angular/core';
import { FormsModule } from '@angular/forms';
import { TranslatePipe } from '@ngx-translate/core';
import { ButtonModule } from '@openng/optimus-ui/button';
import { CHECK_INTERVALS } from '../../../core/api/automation.models.js';
import { errorCodeMessage } from '../../../core/api/api-errors.js';
import type { CategoryRule } from '../../../core/api/categories.models.js';
import { LibraryCategories } from '../../../core/library/library-categories.js';
import { UiDate } from '../../../shared/presentation/ui-date.js';
import { CategoryRuleEditor } from '../../../shared/ui/category-rule-editor/category-rule-editor.js';
import { ChapterChecksState } from '../data-access/chapter-checks.js';

const KNOWN_REASONS = new Set([
  'INTERVENTION_REQUIRED',
  'SERVER_BLOCKED',
  'NO_CHAPTERS',
  'TIMEOUT',
  'SOURCE_UNAVAILABLE',
  'SOURCE_NOT_INSTALLED',
  'RUNTIME_UNAVAILABLE',
  'LIBRARY_NOT_FOUND',
  'LIBRARY_SOURCE_UNKNOWN',
]);

/**
 * The scheduled chapter check: how often it runs and which works it covers, edited here and saved
 * by the automation tab, and its runs with a manual check of the whole library now. The state comes
 * from the [ChapterChecksState] the tab provides.
 */
@Component({
  selector: 'app-check-settings',
  imports: [SettingsSection, LucideLoaderCircle, FormsModule, TranslatePipe, ButtonModule, UiDate, CategoryRuleEditor],
  templateUrl: './check-settings.html',
  styleUrl: './check-settings.scss',
})
export class CheckSettings {
  protected readonly checks = inject(ChapterChecksState);
  protected readonly categories = inject(LibraryCategories);
  protected readonly intervals = CHECK_INTERVALS;
  /** The schedule chosen in the form: an interval in hours, or `off`. */
  readonly interval = model.required<string>();
  readonly rule = model.required<CategoryRule>();
  readonly disabled = input(false);

  /** Translation key of the typed reason of a skip or failure; unknown codes read as a generic failure. */
  protected reasonKey(code: string): string {
    if (KNOWN_REASONS.has(code)) {
      return `checks.reason.${code}`;
    }

    const message = errorCodeMessage(code);

    return message === 'errors.generic' ? 'checks.reason.OTHER' : message;
  }
}
