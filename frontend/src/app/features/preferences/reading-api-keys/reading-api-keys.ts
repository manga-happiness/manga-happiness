import { LucideBookOpen, LucideCheck, LucideCopy, LucideKeyRound, LucideLoaderCircle, LucidePlus, LucideTrash2 } from '@lucide/angular';
import { DOCUMENT } from '@angular/common';
import { Component, ElementRef, Injector, afterNextRender, inject, signal, viewChild } from '@angular/core';
import { FormsModule } from '@angular/forms';
import { TranslatePipe } from '@ngx-translate/core';
import { ButtonModule } from '@openng/optimus-ui/button';
import { DialogModule } from '@openng/optimus-ui/dialog';
import { PanelModule } from '@openng/optimus-ui/panel';
import { ToggleSwitchModule } from '@openng/optimus-ui/toggleswitch';
import type { OpdsKeyOptions, ReadingApiKey, ReadingApiKeyScope } from '../../../core/api/reading-api-keys.models.js';
import { UiDate } from '../../../shared/presentation/ui-date.js';
import { NsfwPreference } from '../../../core/library/nsfw-preference.js';
import { registerPagePart } from '../../../shared/ui/page-form.js';
import { SettingsSection } from '../../../shared/ui/settings-section/settings-section.js';
import { ReadingApiKeys } from '../data-access/reading-api-keys.js';
import { OpdsKeyOptionsEditor } from '../opds-key-options/opds-key-options.js';

/**
 * The **Chaves de API e OPDS** page of Preferences, for every role: personal keys that let external
 * readers (such as Mihon-compatible apps) read the library through the reading API, and OPDS readers
 * through the OPDS catalog with the user `opds` and the key as the password, explained in a panel that
 * starts collapsed. **Nova chave** opens a dialog with the name and scopes; once created, the dialog
 * shows the secret once, with a copy button, and closing it forgets the secret. The scopes and OPDS
 * options of each key and "Ocultar NSFW no OPDS" are a draft saved together by the page's "Salvar";
 * creating and revoking (after the shared confirmation) act at once and leave the draft as it is.
 */
@Component({
  selector: 'app-reading-api-keys',
  imports: [
    LucideBookOpen,
    LucideCheck,
    LucideCopy,
    LucideKeyRound,
    LucideLoaderCircle,
    LucidePlus,
    LucideTrash2,
    FormsModule,
    TranslatePipe,
    ButtonModule,
    DialogModule,
    PanelModule,
    ToggleSwitchModule,
    SettingsSection,
    UiDate,
    OpdsKeyOptionsEditor,
  ],
  providers: [ReadingApiKeys],
  templateUrl: './reading-api-keys.html',
  styleUrl: './reading-api-keys.scss',
})
export class ReadingApiKeysSettings {
  protected readonly keys = inject(ReadingApiKeys);
  private readonly nsfw = inject(NsfwPreference);
  /** "Ocultar NSFW no OPDS", as a draft; null until the preference loads. */
  protected readonly hideNsfwOpds = signal<boolean | null>(null);
  private readonly document = inject(DOCUMENT);
  private readonly injector = inject(Injector);
  private readonly opener = viewChild.required<string, ElementRef<HTMLElement>>('opener', { read: ElementRef });
  private readonly nameField = viewChild<ElementRef<HTMLInputElement>>('nameField');
  private readonly secretField = viewChild<ElementRef<HTMLInputElement>>('secret');
  /** The creation dialog is open. */
  protected readonly creating = signal(false);
  protected readonly name = signal('');
  protected readonly readingEnabled = signal(true);
  protected readonly opdsEnabled = signal(false);
  protected readonly copied = signal(false);
  /** The address to configure in external readers: this application, with any path prefix it is served under. */
  protected readonly serverUrl = new URL('.', this.document.baseURI).href.replace(/\/$/, '');
  /** The Swagger UI page of the reading API contract, served by this server. */
  protected readonly docsUrl = new URL('api/reading/v1/docs', this.document.baseURI).href;
  /** The only user OPDS accepts; the password is the key. */
  protected readonly opdsUser = 'opds';
  /** The OPDS catalog of this server, for OPDS readers. */
  protected readonly opdsUrl = new URL('api/opds/v1.2', this.document.baseURI).href;
  /** Whether this page is served over HTTPS, since OPDS sends the key with every request. */
  protected readonly secure = this.document.location?.protocol === 'https:';

  constructor() {
    registerPagePart<{ hideNsfwOpds: boolean; keys: ReadingApiKey[] }>(
      () => this.keys.loaded() && this.keys.busy() !== 'load' && this.hideNsfwOpds() !== null,
      () => ({ hideNsfwOpds: this.hideNsfwOpds(), ...this.keys.draft() }),
      (saved) => {
        this.keys.applySaved(saved.keys);
        this.nsfw.confirm({ hideNsfwOpds: saved.hideNsfwOpds });
        this.hideNsfwOpds.set(saved.hideNsfwOpds);
      },
    );
    void this.keys.load();
    void this.nsfw.load().then(() => this.hideNsfwOpds.set(this.nsfw.hideOpds()));
  }

  protected openCreate() {
    this.name.set('');
    this.readingEnabled.set(true);
    this.opdsEnabled.set(false);
    this.copied.set(false);
    this.creating.set(true);
  }

  /** Focus starts in the name field. */
  protected shown() {
    this.nameField()?.nativeElement.focus();
  }

  /** Closing forgets the secret of the key just created and returns focus to **Nova chave**. */
  protected closeCreate() {
    if (this.keys.busy() === 'create') {
      return;
    }

    this.dismiss();
    this.creating.set(false);
    afterNextRender(() => this.opener().nativeElement.querySelector('button')?.focus(), { injector: this.injector });
  }

  protected async create() {
    if (this.keys.busy() || !this.name().trim()) {
      return;
    }

    this.copied.set(false);

    const scopes: ReadingApiKeyScope[] = [];

    if (this.readingEnabled()) {
      scopes.push('reading');
    }

    if (this.opdsEnabled()) {
      scopes.push('opds');
    }

    if (await this.keys.create(this.name(), scopes)) {
      this.name.set('');
      this.readingEnabled.set(true);
      this.opdsEnabled.set(false);
      afterNextRender(() => this.secretField()?.nativeElement.focus(), { injector: this.injector });
    }
  }

  protected editScope(key: ReadingApiKey, scope: ReadingApiKeyScope, checkbox: HTMLInputElement) {
    this.keys.editScope(key, scope, checkbox.checked);
  }

  protected editOpds(key: ReadingApiKey, options: OpdsKeyOptions) {
    this.keys.editOpds(key, options);
  }

  protected async copy(secret: string) {
    try {
      await this.document.defaultView?.navigator.clipboard.writeText(secret);
      this.copied.set(true);
    } catch {
      this.copied.set(false);
    }
  }

  private dismiss() {
    this.copied.set(false);
    this.keys.dismissSecret();
  }
}
