import { SettingsSection } from '../../../shared/ui/settings-section/settings-section.js';
import { LucideLoaderCircle } from '@lucide/angular';
import { Component, inject, input, model } from '@angular/core';
import { FormsModule } from '@angular/forms';
import { TranslatePipe } from '@ngx-translate/core';
import { ButtonModule } from '@openng/optimus-ui/button';
import { REFRESH_INTERVALS } from '../../../core/api/automation.models.js';
import { UiDate } from '../../../shared/presentation/ui-date.js';
import { RepositoryRefreshesState } from '../data-access/repository-refreshes.js';

/**
 * The scheduled refresh of every repository index: how often it runs and whether it also updates the
 * installed sources, edited here and saved by the page, its latest run and a refresh now. The state comes from the
 * [RepositoryRefreshesState] the tab provides.
 */
@Component({
  selector: 'app-repository-refresh-settings',
  imports: [SettingsSection, LucideLoaderCircle, FormsModule, TranslatePipe, ButtonModule, UiDate],
  templateUrl: './repository-refresh-settings.html',
  styleUrl: './repository-refresh-settings.scss',
})
export class RepositoryRefreshSettings {
  protected readonly refreshes = inject(RepositoryRefreshesState);
  protected readonly intervals = REFRESH_INTERVALS;
  /** The schedule chosen in the form: an interval in hours, or `off`. */
  readonly interval = model.required<string>();
  readonly updateSources = model.required<boolean>();
  readonly disabled = input(false);
}
