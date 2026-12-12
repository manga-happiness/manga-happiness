import { Component, computed, inject, viewChild } from '@angular/core';
import { RouterLink } from '@angular/router';
import { TranslatePipe } from '@ngx-translate/core';
import { AutomationSettings } from '../automation-settings/automation-settings.js';
import { BackupSettings } from '../backup-settings/backup-settings.js';
import { CatalogCacheSettingsSection } from '../catalog-cache-settings/catalog-cache-settings.js';
import { ChapterCheckSettingsForm } from '../chapter-check-settings-form/chapter-check-settings-form.js';
import { ChapterMaintenanceSettings } from '../chapter-maintenance-settings/chapter-maintenance-settings.js';
import { DefaultCategoriesForm } from '../default-categories-form/default-categories-form.js';
import { DownloadOutputSettings } from '../download-output-settings/download-output-settings.js';
import { ImportSettingsSection } from '../import-settings/import-settings.js';
import { LogSettingsSection } from '../log-settings/log-settings.js';
import { NsfwSettings } from '../nsfw-settings/nsfw-settings.js';
import { OpdsSettings } from '../opds-settings/opds-settings.js';
import { ProxySettings } from '../proxy-settings/proxy-settings.js';
import { RealTimeConversionSettings } from '../real-time-conversion-settings/real-time-conversion-settings.js';
import { RepositoryRefreshSettingsForm } from '../repository-refresh-settings-form/repository-refresh-settings-form.js';
import { RunnerSettings } from '../runner-settings/runner-settings.js';
import { StorageSettings } from '../storage-settings/storage-settings.js';
import { TrackerClientsSettings } from '../tracker-clients/tracker-clients.js';
import { WebhooksOverview } from '../webhooks-overview/webhooks-overview.js';
import { PageForm } from '../../../shared/ui/page-form.js';
import { settingsPageFormProviders } from '../data-access/page-settings-form.js';
import { SaveBar } from '../../../shared/ui/save-bar/save-bar.js';
import { SettingsLayout } from '../../../shared/ui/settings-layout/settings-layout.js';
import { pageLocation } from '../../../shared/ui/settings-layout/page-location.js';
import { settingsCatalog, settingsNavigation } from './settings-navigation.js';

@Component({
  selector: 'app-settings-page',
  providers: [settingsPageFormProviders],
  imports: [
    SaveBar,
    TranslatePipe,
    RouterLink,
    SettingsLayout,
    AutomationSettings,
    BackupSettings,
    CatalogCacheSettingsSection,
    ChapterCheckSettingsForm,
    ChapterMaintenanceSettings,
    DefaultCategoriesForm,
    DownloadOutputSettings,
    ImportSettingsSection,
    LogSettingsSection,
    NsfwSettings,
    OpdsSettings,
    ProxySettings,
    RealTimeConversionSettings,
    RepositoryRefreshSettingsForm,
    RunnerSettings,
    StorageSettings,
    TrackerClientsSettings,
    WebhooksOverview,
  ],
  templateUrl: './settings-page.html',
  styleUrl: './settings-page.scss',
})
export class SettingsPage {
  private readonly backup = viewChild(BackupSettings);
  protected readonly form = inject(PageForm);
  protected readonly location = pageLocation(settingsCatalog);
  protected readonly page = computed(() => this.location().page);
  protected readonly navigation = settingsNavigation;
  /** Backup sections appear after their data loads; a link to one waits for them. */
  protected readonly fragmentReady = computed(() => this.page() !== 'backup' || !!this.backup()?.sectionsReady());
}
