import { Component, computed, inject } from '@angular/core';
import { TranslatePipe } from '@ngx-translate/core';
import { PageForm } from '../../../shared/ui/page-form.js';
import { SaveBar } from '../../../shared/ui/save-bar/save-bar.js';
import { pageLocation } from '../../../shared/ui/settings-layout/page-location.js';
import { SettingsLayout } from '../../../shared/ui/settings-layout/settings-layout.js';
import { preferencesPageFormProviders } from '../data-access/preferences-page-form.js';
import { InterfaceSettings } from '../interface-settings/interface-settings.js';
import { PersonalLibrarySettings } from '../personal-library-settings/personal-library-settings.js';
import { ReaderSettings } from '../reader-settings/reader-settings.js';
import { ReadingApiKeysSettings } from '../reading-api-keys/reading-api-keys.js';
import { TrackerConnections } from '../tracker-connections/tracker-connections.js';
import { WebhookSettings } from '../webhook-settings/webhook-settings.js';
import { preferencesCatalog, preferencesNavigation } from './preferences-navigation.js';

/**
 * The signed-in user's own preferences, one page at a time from a grouped vertical menu, as in
 * "Configurações do servidor": every control of an editable page is a draft written by its single
 * "Salvar", and direct operations (creating or revoking keys, connecting trackers, removing webhooks,
 * applying the reader default to every work) keep their own buttons and confirmations.
 */
@Component({
  selector: 'app-preferences-page',
  imports: [
    TranslatePipe,
    SettingsLayout,
    SaveBar,
    InterfaceSettings,
    ReaderSettings,
    PersonalLibrarySettings,
    TrackerConnections,
    WebhookSettings,
    ReadingApiKeysSettings,
  ],
  providers: [preferencesPageFormProviders],
  templateUrl: './preferences-page.html',
  styleUrl: './preferences-page.scss',
})
export class PreferencesPage {
  protected readonly form = inject(PageForm);
  protected readonly location = pageLocation(preferencesCatalog);
  protected readonly page = computed(() => this.location().page);
  protected readonly navigation = preferencesNavigation;
  /** The provider an authorization just connected, announced once on the trackers page. */
  protected readonly connected = computed(() => this.location().kept?.['connected'] ?? null);
  /** The webhook subpage: an id, `new`, or nothing for the list. */
  protected readonly webhook = computed(() => (this.page() === 'webhooks' ? this.location().kept?.['webhook'] : undefined));
}
