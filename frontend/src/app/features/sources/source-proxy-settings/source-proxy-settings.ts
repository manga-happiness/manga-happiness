import { Component, effect, inject, input, signal, untracked } from '@angular/core';
import { FormsModule } from '@angular/forms';
import { TranslatePipe } from '@ngx-translate/core';
import { ButtonModule } from '@openng/optimus-ui/button';
import { errorMessage } from '../../../core/api/api-errors.js';
import { ProxiesApi } from '../../../core/api/proxies-api.js';
import type { ProxyEndpointDraft, SourceProxy, SourceProxyMode } from '../../../core/api/proxy.models.js';
import { emptyProxyCredential } from '../../../core/api/proxy.models.js';
import { ProxyFields } from '../../settings/proxy-fields/proxy-fields.js';
import { LucideLoaderCircle } from '@lucide/angular';

@Component({
  selector: 'app-source-proxy-settings',
  imports: [FormsModule, TranslatePipe, ButtonModule, ProxyFields, LucideLoaderCircle],
  templateUrl: './source-proxy-settings.html',
  styleUrl: './source-proxy-settings.scss',
})
export class SourceProxySettings {
  private readonly api = inject(ProxiesApi);
  readonly sourceId = input.required<string>();
  readonly admin = input.required<boolean>();
  protected readonly modes: SourceProxyMode[] = ['INHERIT', 'OVERRIDE', 'DISABLED'];
  protected readonly saved = signal<SourceProxy | null>(null);
  protected readonly mode = signal<SourceProxyMode>('INHERIT');
  protected readonly draft = signal<ProxyEndpointDraft>({ address: '', credential: emptyProxyCredential() });
  protected readonly busy = signal(false);
  protected readonly error = signal('');
  private selection = 0;

  constructor() {
    effect(() => {
      const id = this.sourceId();

      untracked(() => void this.load(id));
    });
  }

  private async load(sourceId: string) {
    const selection = ++this.selection;

    this.saved.set(null);
    this.busy.set(false);
    this.error.set('');
    this.draft.set({ address: '', credential: emptyProxyCredential() });

    try {
      const result = await this.api.source(sourceId);

      if (selection === this.selection) this.accept(result);
    } catch (error) {
      if (selection === this.selection) this.error.set(errorMessage(error));
    }
  }

  protected async save() {
    const current = this.saved();

    if (!current || !this.admin() || this.busy()) return;
    const selection = this.selection;

    this.busy.set(true);
    this.error.set('');

    try {
      const draft = this.draft();
      const result = await this.api.saveSource(this.sourceId(), current.revision, this.mode(), { ...draft, address: draft.address.trim() });

      if (selection === this.selection) this.accept(result);
    } catch (error) {
      if (selection === this.selection) this.error.set(errorMessage(error));
    } finally {
      if (selection === this.selection) this.busy.set(false);
    }
  }

  private accept(result: SourceProxy) {
    this.saved.set(result);
    this.mode.set(result.mode);
    this.draft.set({ address: result.address ?? '', credential: emptyProxyCredential() });
  }
}
