import { LucideChevronDown, LucideLoaderCircle, LucidePlugZap, LucideRefreshCw, LucideTrash2 } from '@lucide/angular';
import { NgTemplateOutlet } from '@angular/common';
import { Component, DestroyRef, computed, inject, input, signal } from '@angular/core';
import { FormsModule } from '@angular/forms';
import { TranslatePipe, TranslateService } from '@ngx-translate/core';
import { AccordionModule } from '@openng/optimus-ui/accordion';
import { ButtonModule } from '@openng/optimus-ui/button';
import { SelectModule } from '@openng/optimus-ui/select';
import { TagModule } from '@openng/optimus-ui/tag';
import { ToggleSwitchModule } from '@openng/optimus-ui/toggleswitch';
import { TRACKER_LIBRARY_SYNCS, type TrackerConnection } from '../../../core/api/trackers.models.js';
import { Language } from '../../../core/localization/language.js';
import { Confirmation } from '../../../shared/ui/confirmation.js';
import { PasswordField } from '../../../shared/ui/password-field/password-field.js';
import { TrackerSettings } from '../data-access/tracker-settings.js';
import { registerPagePart } from '../../../shared/ui/page-form.js';
import { SettingsSection } from '../../../shared/ui/settings-section/settings-section.js';
import { UiDate } from '../../../shared/presentation/ui-date.js';

/**
 * The **Rastreadores** page: the signed-in user's zero or more tracker connections, each a
 * collapsible panel, closed at first, with its own test, renewal and removal, its independent
 * triggers (two switches and the period of the whole library synchronization, off at first) kept as
 * a draft until the page's "Salvar", and the providers to connect. A password provider (Kitsu) signs in with a form here,
 * and the password is cleared once sent. Every role manages only their own connections.
 */
@Component({
  selector: 'app-tracker-connections',
  imports: [
    LucideChevronDown,
    LucideLoaderCircle,
    LucidePlugZap,
    LucideRefreshCw,
    LucideTrash2,
    NgTemplateOutlet,
    FormsModule,
    TranslatePipe,
    AccordionModule,
    ButtonModule,
    SelectModule,
    TagModule,
    ToggleSwitchModule,
    PasswordField,
    SettingsSection,
    UiDate,
  ],
  providers: [TrackerSettings],
  templateUrl: './tracker-connections.html',
  styleUrl: './tracker-connections.scss',
})
export class TrackerConnections {
  protected readonly trackers = inject(TrackerSettings);
  private readonly confirmation = inject(Confirmation);
  private readonly destroyRef = inject(DestroyRef);
  private readonly language = inject(Language);
  private readonly translate = inject(TranslateService);
  /** The provider whose authorization just finished, to announce it. */
  readonly connected = input<string | null>(null);
  /** Trackers the user already has a connection to: one per tracker, renewed from its own panel. */
  protected readonly connectedProviders = computed(() => new Set(this.trackers.connections().map((connection) => connection.provider)));
  /** The open sign-in form of a password provider: a new connection, or one to sign in again. */
  protected readonly signing = signal<{ provider: string; connectionId: string | null } | null>(null);
  protected readonly username = signal('');
  protected readonly password = signal('');
  /** The periods offered for the synchronization of the whole library. */
  protected readonly librarySyncs = computed(() => {
    this.language.effective();

    return TRACKER_LIBRARY_SYNCS.map((value) => ({ value, label: String(this.translate.instant(`trackers.librarySync.${value}`)) }));
  });
  protected readonly signInBusy = computed(() => {
    const target = this.signing();

    return !!target && this.trackers.busy().has(target.connectionId ?? target.provider);
  });

  constructor() {
    registerPagePart<{ connections: TrackerConnection[] }>(
      () => this.trackers.loaded() && !this.trackers.loading(),
      () => this.trackers.draft(),
      ({ connections }) => this.trackers.applySaved(connections),
    );
    void this.trackers.load();
  }

  protected passwordProvider(id: string): boolean {
    return this.trackers.providers().find((provider) => provider.id === id)?.auth === 'password';
  }

  /** Connecting again: a password provider opens its form in the panel, an OAuth one leaves for the provider. */
  protected reconnect(connection: TrackerConnection) {
    if (this.passwordProvider(connection.provider)) {
      this.startSignIn(connection.provider, connection.id);
    } else {
      void this.trackers.connect(connection.provider, connection.id);
    }
  }

  protected startSignIn(provider: string, connectionId: string | null = null) {
    this.signing.set({ provider, connectionId });
    this.username.set('');
    this.password.set('');
  }

  protected cancelSignIn() {
    this.signing.set(null);
    this.password.set('');
  }

  protected async signIn() {
    const target = this.signing();
    const username = this.username().trim();
    const password = this.password();

    if (!target || !username || !password || this.signInBusy()) {
      return;
    }

    const signedIn = await this.trackers.signIn(target.provider, username, password, target.connectionId ?? undefined);

    this.password.set('');

    if (signedIn) {
      this.signing.set(null);
    }
  }

  protected async remove(connection: TrackerConnection) {
    const accepted = await this.confirmation.ask(
      {
        header: 'trackers.remove.title',
        message: 'trackers.remove.message',
        params: { provider: this.trackers.providerName(connection.provider), account: connection.accountName },
        accept: 'trackers.remove.confirm',
        reject: 'trackers.remove.cancel',
        destructive: true,
      },
      this.destroyRef,
    );

    if (accepted) {
      await this.trackers.disconnect(connection);
    }
  }
}
