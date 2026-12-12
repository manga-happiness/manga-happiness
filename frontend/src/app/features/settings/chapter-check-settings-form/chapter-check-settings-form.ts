import { registerPagePart } from '../../../shared/ui/page-form.js';
import { Component, inject, signal } from '@angular/core';
import { TranslatePipe } from '@ngx-translate/core';
import type { CategoryRule } from '../../../core/api/categories.models.js';
import { CheckSettings } from '../check-settings/check-settings.js';
import { ChapterChecksState } from '../data-access/chapter-checks.js';

const intervalOf = (hours: number | null) => (hours === null ? 'off' : String(hours));

@Component({
  selector: 'app-chapter-check-settings-form',
  imports: [TranslatePipe, CheckSettings],
  providers: [ChapterChecksState],
  templateUrl: './chapter-check-settings-form.html',
  styleUrl: './chapter-check-settings-form.scss',
})
export class ChapterCheckSettingsForm {
  protected readonly checks = inject(ChapterChecksState);
  protected readonly interval = signal('off');
  protected readonly checkRule = signal<CategoryRule>({ include: [], exclude: [] });
  protected readonly loaded = signal(false);

  constructor() {
    registerPagePart(
      this.loaded,
      () => ({ intervalHours: this.interval() === 'off' ? null : Number(this.interval()), rule: this.checkRule() }),
      ({ checks }: { checks: NonNullable<ReturnType<ChapterChecksState['checks']>> }) => {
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

  private confirm(value: { intervalHours: number | null; rule: CategoryRule }) {
    this.interval.set(intervalOf(value.intervalHours));
    this.checkRule.set(value.rule);
    this.loaded.set(true);
  }
}
