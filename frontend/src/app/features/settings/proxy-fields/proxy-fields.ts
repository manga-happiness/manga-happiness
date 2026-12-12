import { Component, inject, input, model, signal } from '@angular/core';
import { FormsModule } from '@angular/forms';
import { LucideLoaderCircle } from '@lucide/angular';
import { TranslatePipe } from '@ngx-translate/core';
import { ButtonModule } from '@openng/optimus-ui/button';
import { errorMessage } from '../../../core/api/api-errors.js';
import { ProxiesApi } from '../../../core/api/proxies-api.js';
import type { ProxyEndpointDraft, ProxyTestResult } from '../../../core/api/proxy.models.js';
import { emptyProxyCredential, testProxyEndpoint } from '../../../core/api/proxy.models.js';
import { PasswordField } from '../../../shared/ui/password-field/password-field.js';

@Component({
  selector: 'app-proxy-fields',
  imports: [FormsModule, TranslatePipe, ButtonModule, LucideLoaderCircle, PasswordField],
  templateUrl: './proxy-fields.html',
  styleUrl: './proxy-fields.scss',
})
export class ProxyFields {
  private readonly api = inject(ProxiesApi);
  readonly fieldId = input.required<string>();
  readonly disabled = input(false);
  readonly sourceId = input<string>();
  readonly existingId = input<string>();
  readonly hasCredential = input(false);
  readonly draft = model<ProxyEndpointDraft>({ address: '', credential: emptyProxyCredential() });
  protected readonly testing = signal(false);
  protected readonly result = signal<ProxyTestResult | null>(null);
  protected readonly error = signal('');

  protected update(draft: ProxyEndpointDraft) {
    this.draft.set(draft);
    this.result.set(null);
    this.error.set('');
  }

  protected async test() {
    const draft = this.draft();

    this.result.set(null);
    this.error.set('');

    if (!testProxyEndpoint(draft)) {
      this.error.set('proxies.errors.INVALID_PROXY_ADDRESS');

      return;
    }

    this.testing.set(true);

    try {
      const result = await this.api.test(draft, this.sourceId(), this.existingId());

      if (this.draft() === draft) this.result.set(result);
    } catch (error) {
      if (this.draft() === draft) this.error.set(errorMessage(error));
    } finally {
      this.testing.set(false);
    }
  }
}
