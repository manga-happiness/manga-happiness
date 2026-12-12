import { registerPagePart } from '../../../shared/ui/page-form.js';
import { Component, inject, signal } from '@angular/core';
import { TranslatePipe } from '@ngx-translate/core';
import { RepositoryRefreshesState } from '../data-access/repository-refreshes.js';
import { RepositoryRefreshSettings } from '../repository-refresh-settings/repository-refresh-settings.js';

@Component({
  selector: 'app-repository-refresh-settings-form',
  imports: [TranslatePipe, RepositoryRefreshSettings],
  providers: [RepositoryRefreshesState],
  templateUrl: './repository-refresh-settings-form.html',
  styleUrl: './repository-refresh-settings-form.scss',
})
export class RepositoryRefreshSettingsForm {
  protected readonly refreshes = inject(RepositoryRefreshesState);
  protected readonly interval = signal('off');
  protected readonly loaded = signal(false);

  constructor() {
    registerPagePart(
      this.loaded,
      () => ({ repositories: { intervalHours: this.interval() === 'off' ? null : Number(this.interval()) } }),
      ({ repositories }: { repositories: NonNullable<ReturnType<RepositoryRefreshesState['refreshes']>> }) => {
        this.refreshes.apply(repositories);
        this.confirm(repositories.intervalHours);
      },
    );
    void this.load();
  }

  protected async load() {
    await this.refreshes.load();
    const value = this.refreshes.refreshes();

    if (value) {
      this.confirm(value.intervalHours);
    }
  }

  private confirm(hours: number | null) {
    const interval = hours === null ? 'off' : String(hours);

    this.loaded.set(true);
    this.interval.set(interval);
  }
}
