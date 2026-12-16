import { SettingsSection } from '../../../shared/ui/settings-section/settings-section.js';
import { LucideLoaderCircle } from '@lucide/angular';
import { Component, inject, input, model, signal } from '@angular/core';
import { FormsModule } from '@angular/forms';
import { TranslatePipe } from '@ngx-translate/core';
import { ButtonModule } from '@openng/optimus-ui/button';
import { DEFAULT_CHECK_CRON } from '../../../core/api/automation.models.js';
import type { AutomaticCheckSettings, CheckRun } from '../../../core/api/automation.models.js';
import type { CategoryRule } from '../../../core/api/categories.models.js';
import { LibraryCategories } from '../../../core/library/library-categories.js';
import { UiDate } from '../../../shared/presentation/ui-date.js';
import { CategoryRuleEditor } from '../../../shared/ui/category-rule-editor/category-rule-editor.js';
import { CheckRunWorks } from '../check-run-works/check-run-works.js';
import { ChapterChecksState } from '../data-access/chapter-checks.js';

/** The options that skip works in automatic updates, in the order the page shows them. */
const SKIP_OPTIONS = ['skipUnread', 'skipNotStarted', 'skipCompleted', 'skipCancelled', 'skipHiatus'] as const;

type SkipOption = (typeof SKIP_OPTIONS)[number];

/**
 * The automatic updates: their cron, which works they skip and which categories they cover, edited
 * here and saved by the page, and their runs with a check of the library now that ignores only the
 * cron. Each run shows its summary and opens its works in a dialog. The state comes from the
 * [ChapterChecksState] the page provides.
 */
@Component({
  selector: 'app-check-settings',
  imports: [SettingsSection, LucideLoaderCircle, FormsModule, TranslatePipe, ButtonModule, UiDate, CategoryRuleEditor, CheckRunWorks],
  templateUrl: './check-settings.html',
  styleUrl: './check-settings.scss',
})
export class CheckSettings {
  protected readonly checks = inject(ChapterChecksState);
  protected readonly categories = inject(LibraryCategories);
  protected readonly skipOptions = SKIP_OPTIONS;
  protected readonly defaultCron = DEFAULT_CHECK_CRON;
  readonly automatic = model.required<AutomaticCheckSettings>();
  readonly rule = model.required<CategoryRule>();
  readonly disabled = input(false);
  /** The run whose works the dialog lists, or null while it is closed. */
  protected readonly shownRun = signal<CheckRun | null>(null);

  protected setEnabled(value: string) {
    this.automatic.update((current) => ({ ...current, enabled: value === 'cron' }));
  }

  protected setCron(cron: string) {
    this.automatic.update((current) => ({ ...current, cron }));
  }

  protected setSkip(option: SkipOption, value: boolean) {
    this.automatic.update((current) => ({ ...current, [option]: value }));
  }
}
