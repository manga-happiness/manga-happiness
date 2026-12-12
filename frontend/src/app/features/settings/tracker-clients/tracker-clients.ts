import { SettingsSection } from '../../../shared/ui/settings-section/settings-section.js';
import { registerPagePart } from '../../../shared/ui/page-form.js';
import { LucideCheck, LucideCopy, LucidePlugZap, LucideTrash2 } from '@lucide/angular';
import { DOCUMENT } from '@angular/common';
import { Component, DestroyRef, effect, inject, signal, untracked } from '@angular/core';
import { FormsModule } from '@angular/forms';
import { TranslatePipe } from '@ngx-translate/core';
import { AccordionModule } from '@openng/optimus-ui/accordion';
import { TagModule } from '@openng/optimus-ui/tag';
import type { TrackerClient } from '../../../core/api/trackers.models.js';
import { Confirmation } from '../../../shared/ui/confirmation.js';
import { PasswordField } from '../../../shared/ui/password-field/password-field.js';
import { TrackerClients } from '../data-access/tracker-clients.js';
import { trackerRedirects } from '../data-access/tracker-redirects.js';
import type { Redirect } from '../data-access/tracker-redirects.js';

interface Draft {
  clientId: string;
  secret: string;
  clearSecret: boolean;
  remove: boolean;
}

/**
 * The tracker clients of the server settings (administrators): one collapsible panel, closed at
 * first, for each provider that needs a registered OAuth client, with the redirect URL to register,
 * the client id, a write-only secret, and saving, testing and removing. Users connect their own
 * accounts in Preferências.
 */
@Component({
  selector: 'app-tracker-clients',
  imports: [
    SettingsSection,
    LucideCheck,
    LucideCopy,
    LucidePlugZap,
    LucideTrash2,
    FormsModule,
    TranslatePipe,
    AccordionModule,
    TagModule,
    PasswordField,
  ],
  providers: [TrackerClients],
  templateUrl: './tracker-clients.html',
  styleUrl: './tracker-clients.scss',
})
export class TrackerClientsSettings {
  protected readonly trackers = inject(TrackerClients);
  private readonly confirmation = inject(Confirmation);
  private readonly destroyRef = inject(DestroyRef);
  private readonly document = inject(DOCUMENT);
  private readonly draftsState = signal<Readonly<Record<string, Draft>>>({});
  protected readonly drafts = this.draftsState.asReadonly();
  protected readonly invalidClient = signal<string | null>(null);
  protected readonly copied = signal<string | null>(null);

  constructor() {
    registerPagePart(
      () =>
        this.trackers.loaded() &&
        !this.trackers.loading() &&
        !this.trackers.busy().size &&
        this.trackers
          .clients()
          .filter((client) => client.required)
          .every((client) => !!this.drafts()[client.provider]),
      () => this.trackerDraft(),
      ({ trackers }: { trackers: TrackerClient[] }) => {
        this.draftsState.set({});
        this.invalidClient.set(null);
        this.trackers.applyClients(trackers);
      },
    );
    void this.trackers.load();
    // Loaded clients fill the forms once; later edits stay the administrator's.
    effect(() => {
      const clients = this.trackers.clients();

      untracked(() =>
        this.draftsState.update((drafts) => {
          const next = { ...drafts };

          for (const client of clients) {
            next[client.provider] ??= { clientId: client.clientId ?? '', secret: '', clearSecret: false, remove: false };
          }

          return next;
        }),
      );
    });
  }

  /**
   * The redirect URLs this server knows: the address this page is opened at (the document base,
   * deployment prefix included) and the public base it is configured with. Other addresses people
   * use (a network IP, a domain) follow the same pattern and must be registered too.
   */
  protected redirects(provider: string): Redirect[] {
    return trackerRedirects(provider, this.document.baseURI, this.trackers.publicUrl());
  }

  protected edit(provider: string, patch: Partial<Draft>) {
    this.draftsState.update((drafts) => ({ ...drafts, [provider]: { ...drafts[provider]!, ...patch } }));
  }

  protected async copy(provider: string) {
    try {
      // One URL per line, as the provider's redirect field expects.
      await this.document.defaultView?.navigator.clipboard.writeText(
        this.redirects(provider)
          .map((redirect) => redirect.url)
          .join('\n'),
      );
      this.copied.set(provider);
    } catch {
      this.copied.set(null);
    }
  }

  private trackerDraft() {
    const clients = this.trackers.clients().filter((client) => client.required);
    const drafts = this.drafts();
    const invalid = clients.find(({ provider, clientId }) => {
      const draft = drafts[provider]!;

      return !draft.remove && !draft.clientId.trim() && (!!clientId || !!draft.secret.trim() || draft.clearSecret);
    });

    this.invalidClient.set(invalid?.provider ?? null);

    if (invalid) return null;

    return {
      trackers: clients.map(({ provider, clientId }) => {
        const draft = drafts[provider]!;
        const id = draft.clientId.trim();
        const secret = draft.secret.trim();

        if (draft.remove) return { provider, mode: 'REMOVE' };
        if (id === (clientId ?? '') && !secret && !draft.clearSecret) return { provider, mode: 'KEEP' };

        return { provider, mode: 'REPLACE', clientId: id, clientSecret: secret || null, keepSecret: !secret && !draft.clearSecret };
      }),
    };
  }

  protected async remove(provider: string, name: string) {
    const accepted = await this.confirmation.ask(
      {
        header: 'trackerClients.remove.title',
        message: 'trackerClients.remove.message',
        params: { provider: name },
        accept: 'trackerClients.remove.confirm',
        reject: 'trackerClients.remove.cancel',
        destructive: true,
      },
      this.destroyRef,
    );

    if (accepted) this.edit(provider, { remove: true });
  }
}
