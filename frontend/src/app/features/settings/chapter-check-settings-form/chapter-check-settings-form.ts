import { registerPagePart } from '../../../shared/ui/page-form.js';
import { Component, inject, signal } from '@angular/core';
import { TranslatePipe } from '@ngx-translate/core';
import { DEFAULT_CHECK_CRON } from '../../../core/api/automation.models.js';
import type { AutomaticCheckSettings, ChapterChecks } from '../../../core/api/automation.models.js';
import type { CategoryRule } from '../../../core/api/categories.models.js';
import { CheckSettings } from '../check-settings/check-settings.js';
import { ChapterChecksState } from '../data-access/chapter-checks.js';

/** The automatic update fields of a saved value. */
function automaticOf(value: ChapterChecks): AutomaticCheckSettings {
  return {
    enabled: value.enabled,
    cron: value.cron,
    skipUnread: value.skipUnread,
    skipNotStarted: value.skipNotStarted,
    skipCompleted: value.skipCompleted,
    skipCancelled: value.skipCancelled,
    skipHiatus: value.skipHiatus,
  };
}

@Component({
  selector: 'app-chapter-check-settings-form',
  imports: [TranslatePipe, CheckSettings],
  providers: [ChapterChecksState],
  templateUrl: './chapter-check-settings-form.html',
  styleUrl: './chapter-check-settings-form.scss',
})
export class ChapterCheckSettingsForm {
  protected readonly checks = inject(ChapterChecksState);
  protected readonly automatic = signal<AutomaticCheckSettings>({
    enabled: true,
    cron: DEFAULT_CHECK_CRON,
    skipUnread: true,
    skipNotStarted: true,
    skipCompleted: true,
    skipCancelled: true,
    skipHiatus: true,
  });
  protected readonly checkRule = signal<CategoryRule>({ include: [], exclude: [] });
  protected readonly loaded = signal(false);

  constructor() {
    registerPagePart(
      this.loaded,
      () => ({ automatic: { ...this.automatic(), cron: this.automatic().cron.trim() }, rule: this.checkRule() }),
      ({ checks }: { checks: ChapterChecks }) => {
        this.checks.apply(checks);
        this.confirm(checks);
      },
    );
    void this.load();
  }

  protected async load() {
    await this.checks.load();
    const value = this.checks.checks();

    if (value) {
      this.confirm(value);
    }
  }

  private confirm(value: ChapterChecks) {
    this.automatic.set(automaticOf(value));
    this.checkRule.set(value.rule);
    this.loaded.set(true);
  }
}
