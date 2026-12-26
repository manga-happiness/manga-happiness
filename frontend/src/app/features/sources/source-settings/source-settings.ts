import { LucideLoaderCircle } from '@lucide/angular';
import { Component, computed, effect, inject, input, output, signal, untracked } from '@angular/core';
import { FormsModule } from '@angular/forms';
import { TranslatePipe } from '@ngx-translate/core';
import { ButtonModule } from '@openng/optimus-ui/button';
import { CatalogApi } from '../../../core/api/catalog-api.js';
import { RuntimeApi } from '../../../core/api/runtime-api.js';
import { errorMessage } from '../../../core/api/api-errors.js';
import type { Definition, Preferences, Source } from '../../../core/api/catalog.models.js';
import type { Identity } from '../../../core/api/runtime.models.js';
import { AuthSession } from '../../../core/auth/auth-session.js';
import { RuntimeStatus } from '../../../core/runtime-status/runtime-status.js';
import { SourceText } from '../../../shared/presentation/source-text.js';
import { SourcePageDelivery } from '../source-page-delivery/source-page-delivery.js';
import { SourceProxySettings } from '../source-proxy-settings/source-proxy-settings.js';

/**
 * Preferences and session identity of one installed source. Selecting another source resets
 * drafts and messages; responses for a previous selection are ignored. Cookie drafts
 * are cleared after they are applied and are never kept in browser storage.
 */
@Component({
  selector: 'app-source-settings',
  imports: [LucideLoaderCircle, TranslatePipe, SourceText, FormsModule, ButtonModule, SourcePageDelivery, SourceProxySettings],
  templateUrl: './source-settings.html',
  styleUrl: './source-settings.scss',
})
export class SourceSettings {
  private readonly catalogApi = inject(CatalogApi);
  private readonly runtimeApi = inject(RuntimeApi);
  private readonly runtime = inject(RuntimeStatus);
  private readonly auth = inject(AuthSession);
  /** Saving preferences and the session identity is administration; curators only read them. */
  protected readonly admin = computed(() => this.auth.hasRole('admin'));
  readonly source = input.required<Source>();
  readonly closed = output<void>();
  protected readonly preferences = signal<Preferences | null>(null);
  protected readonly values = signal<Record<string, unknown>>({});
  protected readonly busy = signal(false);
  protected readonly error = signal('');
  protected readonly saved = signal('');
  protected readonly userAgent = signal('');
  protected readonly cookies = signal('');
  protected readonly cookieUrl = signal('');
  protected readonly session = computed(() => this.runtime.snapshot().sessions.find((s) => s.sourceId === this.source().id));
  /** Which User-Agent the source uses now, in one sentence. */
  protected readonly userAgentText = computed(() => {
    const session = this.session();
    const origin = session?.ownUserAgent ? 'OWN' : (session?.userAgentOrigin ?? 'SHARED');

    return `sources.userAgentOrigin.${origin}`;
  });
  private selection = 0;

  constructor() {
    effect(() => {
      const id = this.source().id;

      untracked(() => void this.select(id));
    });
  }

  private async select(id: string) {
    const selection = ++this.selection;

    this.preferences.set(null);
    this.busy.set(false);
    this.error.set('');
    this.saved.set('');
    this.cookies.set('');
    this.userAgent.set('');
    this.cookieUrl.set('');

    try {
      const result = await this.catalogApi.preferences(id);

      if (selection !== this.selection) {
        return;
      }

      this.preferences.set(result);
      this.values.set(result.values);
    } catch (error) {
      if (selection === this.selection) {
        this.error.set(errorMessage(error));
      }
    }
  }

  protected value(definition: Definition) {
    return this.values()[definition.id] ?? definition.defaultValue;
  }

  protected preference(id: string, value: unknown) {
    this.values.update((values) => ({ ...values, [id]: value }));
    this.saved.set('');
  }

  protected async savePreferences() {
    const selection = this.selection;

    this.busy.set(true);
    this.error.set('');

    try {
      const values = await this.catalogApi.savePreferences(this.source().id, this.values());

      if (selection !== this.selection) {
        return;
      }

      this.values.set(values);
      this.saved.set('sources.saved');
    } catch (error) {
      if (selection === this.selection) {
        this.error.set(errorMessage(error));
      }
    } finally {
      if (selection === this.selection) {
        this.busy.set(false);
      }
    }
  }

  protected async saveIdentity() {
    const session = this.session();

    if (!session) {
      return;
    }

    const cookies = this.cookies()
      .split(/\r?\n/)
      .map((value) => value.trim())
      .filter(Boolean);

    if (cookies.length && !this.cookieUrl().trim()) {
      this.error.set('sources.originRequired');

      return;
    }

    const selection = this.selection;

    this.busy.set(true);
    this.error.set('');
    const userAgent = this.userAgent().trim();
    // An empty User-Agent shares the verification browser's again; one of its own makes this source skip the solvers.
    const identity: Identity = {
      ...(userAgent ? { userAgent } : {}),
      cookies: cookies.map((cookie) => ({ url: this.cookieUrl().trim(), cookie })),
    };

    try {
      await this.runtimeApi.identity(session, identity);

      if (selection !== this.selection) {
        return;
      }

      this.cookies.set('');
      this.saved.set('sources.identityApplied');
      await this.runtime.refreshRuntime();
    } catch (error) {
      if (selection === this.selection) {
        this.error.set(errorMessage(error));
      }
    } finally {
      if (selection === this.selection) {
        this.busy.set(false);
      }
    }
  }
}
