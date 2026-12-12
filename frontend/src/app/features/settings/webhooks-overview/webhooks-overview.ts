import { SettingsSection } from '../../../shared/ui/settings-section/settings-section.js';
import { Component, inject, signal } from '@angular/core';
import { TranslatePipe } from '@ngx-translate/core';
import { errorMessage } from '../../../core/api/api-errors.js';
import { WebhooksApi } from '../../../core/api/webhooks-api.js';
import type { WebhookOverview } from '../../../core/api/webhooks.models.js';
import { UiDate } from '../../../shared/presentation/ui-date.js';

/** The Webhooks tab of the server settings: every user's webhooks, read only and without header values. */
@Component({
  selector: 'app-webhooks-overview',
  imports: [SettingsSection, TranslatePipe, UiDate],
  templateUrl: './webhooks-overview.html',
  styleUrl: './webhooks-overview.scss',
})
export class WebhooksOverview {
  private readonly api = inject(WebhooksApi);
  protected readonly webhooks = signal<WebhookOverview[]>([]);
  protected readonly loaded = signal(false);
  protected readonly error = signal('');

  constructor() {
    void this.load();
  }

  protected async load() {
    this.error.set('');

    try {
      this.webhooks.set(await this.api.overview());
      this.loaded.set(true);
    } catch (error) {
      this.error.set(errorMessage(error));
    }
  }
}
