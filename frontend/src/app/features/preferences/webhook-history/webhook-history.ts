import { Component, input, output } from '@angular/core';
import { TranslatePipe } from '@ngx-translate/core';
import type { WebhookDelivery } from '../../../core/api/webhooks.models.js';
import { UiDate } from '../../../shared/presentation/ui-date.js';
import { SettingsSection } from '../../../shared/ui/settings-section/settings-section.js';

const KNOWN_ERRORS = new Set([
  'WEBHOOK_TIMEOUT',
  'WEBHOOK_CONNECTION_FAILED',
  'WEBHOOK_HTTP_STATUS',
  'WEBHOOK_INVALID_TEMPLATE',
  'WEBHOOK_INVALID_URL',
]);

/** The latest deliveries of a webhook, newest first, each of them can be sent again. */
@Component({
  selector: 'app-webhook-history',
  imports: [TranslatePipe, UiDate, SettingsSection],
  templateUrl: './webhook-history.html',
  styleUrl: './webhook-history.scss',
})
export class WebhookHistory {
  readonly deliveries = input.required<readonly WebhookDelivery[]>();
  readonly busy = input(false);
  readonly resend = output<WebhookDelivery>();
  readonly refresh = output<void>();

  protected errorKey(code: string): string {
    return `webhooks.error.${KNOWN_ERRORS.has(code) ? code : 'OTHER'}`;
  }
}
